package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import kz.nciskve.service.MediaService;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static kz.nciskve.service.DatabaseService.*;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final DatabaseService db;
    private final AuthService auth;
    private final MediaService media;

    public ChatController(DatabaseService db, AuthService auth, MediaService media) {
        this.db = db;
        this.auth = auth;
        this.media = media;
    }

    private boolean canSendInAppChat(Map<String, Object> user) {
        String role = str(user.get("role"));
        return !"auditor".equals(role) && !"tech_support".equals(role);
    }

    private String resolveSenderSide(Map<String, Object> user) {
        String role = str(user.get("role"));
        if ("customer".equals(role)) return "customer";
        if ("sys_admin".equals(role)) return "operator";
        return "executor";
    }

    private String resolveSenderOrg(Map<String, Object> user) {
        String role = str(user.get("role"));
        if ("customer".equals(role)) {
            String cname = str(user.get("customer_name"));
            if (!cname.isEmpty()) return cname;
            String org = str(user.get("org_name"));
            return org.isEmpty() ? "Физическое лицо" : org;
        }
        String ename = str(user.get("executor_name"));
        if (!ename.isEmpty()) return ename;
        return str(user.get("org_name"));
    }

    @GetMapping("/chat/threads")
    public Map<String, Object> listChatThreads(
            @RequestParam(value = "q", required = false) String q,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");

        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        // params order for SELECT subqueries: uid (for unread), then WHERE params
        params.add(uid);
        params.add(uid);

        conds.add(tf.sql());
        params.addAll(tf.params());

        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(a.application_number LIKE ? OR a.title LIKE ? OR c.name LIKE ? OR e.name LIKE ?)");
            for (int i = 0; i < 4; i++) params.add(like);
        }

        return db.inTransaction(conn -> {
            List<Map<String, Object>> rows = db.queryListParams(
                    conn,
                    """
                    SELECT a.id AS application_id, a.application_number, a.title, a.status,
                           a.customer_id, c.name AS customer_name, c.entity_type AS customer_entity_type,
                           a.executor_id, e.name AS executor_name,
                           (SELECT COUNT(*) FROM application_chat_messages m WHERE m.application_id = a.id) AS messages_count,
                           (SELECT COUNT(*) FROM application_chat_messages m
                            WHERE m.application_id = a.id
                              AND m.sender_id != ?
                              AND m.id > COALESCE((SELECT r.last_read_message_id FROM application_chat_reads r WHERE r.user_id = ? AND r.application_id = a.id), 0)
                           ) AS unread_count,
                           (SELECT m.body FROM application_chat_messages m WHERE m.application_id = a.id ORDER BY m.id DESC LIMIT 1) AS last_message_body,
                           (SELECT m.sender_name FROM application_chat_messages m WHERE m.application_id = a.id ORDER BY m.id DESC LIMIT 1) AS last_message_sender,
                           (SELECT m.sender_side FROM application_chat_messages m WHERE m.application_id = a.id ORDER BY m.id DESC LIMIT 1) AS last_message_side,
                           (SELECT m.attachment_name FROM application_chat_messages m WHERE m.application_id = a.id ORDER BY m.id DESC LIMIT 1) AS last_message_attachment,
                           (SELECT m.created_at FROM application_chat_messages m WHERE m.application_id = a.id ORDER BY m.id DESC LIMIT 1) AS last_message_at,
                           a.updated_at
                    FROM applications a
                    JOIN customers c ON c.id = a.customer_id
                    JOIN executors e ON e.id = a.executor_id
                    WHERE %s
                    ORDER BY COALESCE(last_message_at, a.updated_at) DESC, a.id DESC
                    """.formatted(String.join(" AND ", conds)),
                    params
            );
            long totalUnread = 0L;
            for (Map<String, Object> r : rows) {
                totalUnread += asLong(r.get("unread_count")) != null ? asLong(r.get("unread_count")) : 0L;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("threads", rows);
            out.put("total_unread", totalUnread);
            out.put("can_send", canSendInAppChat(user));
            return out;
        });
    }

    @GetMapping("/applications/{applicationId}/chat")
    public Map<String, Object> getApplicationChat(
            @PathVariable long applicationId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(
                    conn,
                    """
                    SELECT a.id, a.application_number, a.title, a.status, a.customer_id, a.executor_id,
                           c.name AS customer_name, c.entity_type AS customer_entity_type,
                           e.name AS executor_name
                    FROM applications a
                    JOIN customers c ON c.id = a.customer_id
                    JOIN executors e ON e.id = a.executor_id
                    WHERE a.id = ?
                    """,
                    applicationId
            );
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            List<Map<String, Object>> messages = db.queryList(
                    conn,
                    """
                    SELECT id, application_id, sender_id, sender_name, sender_role, sender_side, sender_org,
                           body, attachment_name, attachment_size, created_at
                    FROM application_chat_messages
                    WHERE application_id = ?
                    ORDER BY id ASC
                    """,
                    applicationId
            );
            for (Map<String, Object> m : messages) {
                String r = str(m.get("sender_role"));
                m.put("sender_role_label_ru", AuthService.ROLE_LABELS_RU.getOrDefault(r, r));
                m.put("sender_role_label_kz", AuthService.ROLE_LABELS_KZ.getOrDefault(r, r));
                media.enrichMessageMedia(m);
            }

            if (!messages.isEmpty()) {
                long maxId = asLong(messages.get(messages.size() - 1).get("id"));
                db.update(
                        conn,
                        """
                        INSERT INTO application_chat_reads (user_id, application_id, last_read_message_id, updated_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(user_id, application_id)
                        DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                      updated_at = excluded.updated_at
                        """,
                        uid, applicationId, maxId, DatabaseService.utcNow()
                );
            }

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("application", appData);
            resp.put("messages", messages);
            resp.put("can_send", canSendInAppChat(user));
            return resp;
        });
    }

    @PostMapping(value = "/applications/{applicationId}/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> sendChatMessageJson(
            @PathVariable long applicationId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        String body = str(payload.get("body")).trim();
        return saveChatMessage(user, applicationId, body, null);
    }

    @PostMapping(value = "/applications/{applicationId}/chat", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> sendChatMessageMultipart(
            @PathVariable long applicationId,
            @RequestParam(value = "body", defaultValue = "") String body,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        return saveChatMessage(user, applicationId, body.trim(), file);
    }

    private Map<String, Object> saveChatMessage(Map<String, Object> user, long applicationId, String body, MultipartFile file) throws IOException {
        if (!canSendInAppChat(user)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Данная роль имеет права только на просмотр переписки по заявке");
        }
        boolean hasFile = file != null && !file.isEmpty();
        if (body.isEmpty() && !hasFile) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Введите текст сообщения или прикрепите файл");
        }
        if (body.length() > 4000) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Сообщение слишком длинное (максимум 4000 символов)");
        }

        byte[] fileBytes = null;
        String origName = "";
        if (hasFile) {
            fileBytes = file.getBytes();
            if (fileBytes.length > MediaService.MAX_ATTACHMENT_BYTES) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Максимальный размер вложения — 150 МБ");
            }
            origName = file.getOriginalFilename() != null ? Path.of(file.getOriginalFilename()).getFileName().toString() : "attachment.bin";
        }

        final byte[] fBytes = fileBytes;
        final String fOrigName = origName;
        final String finalBody = body;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            String storedPath = "";
            long fileSize = 0L;
            if (fBytes != null) {
                int dot = fOrigName.lastIndexOf('.');
                String ext = (dot >= 0 && dot < fOrigName.length() - 1)
                        ? fOrigName.substring(dot + 1).toLowerCase().replaceAll("[^a-z0-9]", "")
                        : "bin";
                if (ext.isEmpty()) ext = "bin";
                String safeName = "chat_" + applicationId + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) + "." + ext;
                Path dest = db.getUploadsDir().resolve(safeName);
                Files.write(dest, fBytes);
                storedPath = dest.toString();
                fileSize = fBytes.length;
            }

            String now = DatabaseService.utcNow();
            long uid = asLong(user.get("id"));
            String side = resolveSenderSide(user);
            String senderOrg = resolveSenderOrg(user);

            long msgId = db.insert(
                    conn,
                    """
                    INSERT INTO application_chat_messages (
                        application_id, sender_id, sender_name, sender_role, sender_side, sender_org,
                        body, attachment_name, attachment_path, attachment_size, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    applicationId, uid, str(user.get("full_name")), str(user.get("role")),
                    side, senderOrg, finalBody, fOrigName, storedPath, fileSize, now
            );

            db.update(
                    conn,
                    """
                    INSERT INTO application_chat_reads (user_id, application_id, last_read_message_id, updated_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(user_id, application_id)
                    DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                  updated_at = excluded.updated_at
                    """,
                    uid, applicationId, msgId, now
            );

            String auditSnippet = !finalBody.isEmpty()
                    ? (finalBody.length() > 80 ? finalBody.substring(0, 80) + "..." : finalBody)
                    : ("Вложение: " + fOrigName);
            db.logAudit(
                    conn, user, "CHAT_MESSAGE", "application", appData.get("application_number"),
                    "Сообщение в чате заявки (" + side + "): " + auditSnippet
            );

            Map<String, Object> saved = db.queryOne(
                    conn,
                    """
                    SELECT id, application_id, sender_id, sender_name, sender_role, sender_side, sender_org,
                           body, attachment_name, attachment_size, created_at
                    FROM application_chat_messages WHERE id = ?
                    """,
                    msgId
            );
            String r = str(saved.get("sender_role"));
            saved.put("sender_role_label_ru", AuthService.ROLE_LABELS_RU.getOrDefault(r, r));
            saved.put("sender_role_label_kz", AuthService.ROLE_LABELS_KZ.getOrDefault(r, r));
            media.enrichMessageMedia(saved);
            return Map.of("message", saved);
        });
    }

    @GetMapping("/applications/{applicationId}/chat/{messageId}/attachment")
    public ResponseEntity<Resource> downloadChatAttachment(
            @PathVariable long applicationId,
            @PathVariable long messageId,
            @RequestParam(value = "inline", defaultValue = "false") boolean inline,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        Map<String, Object> msg = db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);
            Map<String, Object> row = db.queryOne(
                    conn,
                    "SELECT * FROM application_chat_messages WHERE id = ? AND application_id = ?",
                    messageId, applicationId
            );
            if (row == null || str(row.get("attachment_path")).isEmpty() || !Files.exists(Path.of(str(row.get("attachment_path"))))) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Файл вложения не найден");
            }
            return row;
        });

        return media.buildFileResponse(
                Path.of(str(msg.get("attachment_path"))),
                str(msg.get("attachment_name")),
                inline
        );
    }
}
