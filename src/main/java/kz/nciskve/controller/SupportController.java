package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import kz.nciskve.service.EcpService;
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
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

import static kz.nciskve.service.DatabaseService.*;

@RestController
@RequestMapping("/api")
public class SupportController {

    private static final Set<String> VALID_CATEGORIES = Set.of("ecp", "documents", "workflow", "access", "bug", "other");
    private static final Set<String> VALID_PRIORITIES = Set.of("low", "normal", "high", "critical");
    private static final Set<String> VALID_STATUSES = Set.of("open", "in_progress", "waiting_user", "resolved", "closed");

    private final DatabaseService db;
    private final AuthService auth;
    private final EcpService ecp;
    private final MediaService media;

    public SupportController(DatabaseService db, AuthService auth, EcpService ecp, MediaService media) {
        this.db = db;
        this.auth = auth;
        this.ecp = ecp;
        this.media = media;
    }

    private boolean isSupportAgent(Map<String, Object> user) {
        String role = str(user.get("role"));
        return "tech_support".equals(role) || "sys_admin".equals(role);
    }

    private String statusLabelRu(String status) {
        return switch (status) {
            case "open" -> "Открыто";
            case "in_progress" -> "В работе";
            case "waiting_user" -> "Ожидает ответа пользователя";
            case "resolved" -> "Решено";
            case "closed" -> "Закрыто";
            default -> status;
        };
    }

    private String resolveRequesterOrg(Map<String, Object> user) {
        String ename = str(user.get("executor_name"));
        if (!ename.isEmpty()) return ename;
        String cname = str(user.get("customer_name"));
        if (!cname.isEmpty()) return cname;
        String org = str(user.get("org_name"));
        return org.isEmpty() ? ("legal".equals(str(user.get("entity_type"))) ? "Юридическое лицо" : "Физическое лицо") : org;
    }

    // ==================== NOTIFICATIONS / BADGES SUMMARY ====================

    @GetMapping("/notifications/summary")
    public Map<String, Object> notificationsSummary(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        boolean agent = isSupportAgent(user);
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");

        return db.inTransaction(conn -> {
            List<Object> chatParams = new ArrayList<>();
            chatParams.add(uid);
            chatParams.add(uid);
            chatParams.addAll(tf.params());
            long chatUnread = db.queryLongParams(
                    conn,
                    """
                    SELECT COUNT(*)
                    FROM application_chat_messages m
                    JOIN applications a ON a.id = m.application_id
                    WHERE m.sender_id != ?
                      AND m.id > COALESCE((SELECT r.last_read_message_id FROM application_chat_reads r WHERE r.user_id = ? AND r.application_id = m.application_id), 0)
                      AND %s
                    """.formatted(tf.sql()),
                    chatParams
            );

            long supportUnread;
            long openTickets;
            if (agent) {
                supportUnread = db.queryLong(
                        conn,
                        """
                        SELECT COUNT(*)
                        FROM support_messages m
                        WHERE m.sender_id != ?
                          AND m.id > COALESCE((SELECT r.last_read_message_id FROM support_ticket_reads r WHERE r.user_id = ? AND r.ticket_id = m.ticket_id), 0)
                        """,
                        uid, uid
                );
                openTickets = db.queryLong(
                        conn,
                        "SELECT COUNT(*) FROM support_tickets WHERE status IN ('open', 'in_progress')"
                );
            } else {
                supportUnread = db.queryLong(
                        conn,
                        """
                        SELECT COUNT(*)
                        FROM support_messages m
                        JOIN support_tickets t ON t.id = m.ticket_id
                        WHERE t.requester_id = ?
                          AND m.is_internal = 0
                          AND m.sender_id != ?
                          AND m.id > COALESCE((SELECT r.last_read_message_id FROM support_ticket_reads r WHERE r.user_id = ? AND r.ticket_id = m.ticket_id), 0)
                        """,
                        uid, uid, uid
                );
                openTickets = db.queryLong(
                        conn,
                        "SELECT COUNT(*) FROM support_tickets WHERE requester_id = ? AND status NOT IN ('closed')",
                        uid
                );
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("chat_unread", chatUnread);
            out.put("support_unread", supportUnread);
            out.put("open_support_tickets", openTickets);
            out.put("is_support_agent", agent);
            return out;
        });
    }

    // ==================== SUPPORT TICKETS ====================

    @GetMapping("/support/tickets")
    public Map<String, Object> listTickets(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "priority", required = false) String priority,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "assigned", required = false) String assigned,
            @RequestParam(value = "q", required = false) String q,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        boolean agent = isSupportAgent(user);

        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        // Subquery params: unread_count (agent sees all messages, non-agent excludes is_internal=1)
        params.add(uid);
        params.add(uid);

        conds.add("1=1");
        if (!agent) {
            conds.add("t.requester_id = ?");
            params.add(uid);
        }
        if (status != null && !status.isBlank() && !"all".equals(status)) {
            conds.add("t.status = ?");
            params.add(status);
        }
        if (priority != null && !priority.isBlank() && !"all".equals(priority)) {
            conds.add("t.priority = ?");
            params.add(priority);
        }
        if (category != null && !category.isBlank() && !"all".equals(category)) {
            conds.add("t.category = ?");
            params.add(category);
        }
        if (agent && assigned != null && !assigned.isBlank()) {
            if ("mine".equals(assigned)) {
                conds.add("t.assigned_to = ?");
                params.add(uid);
            } else if ("unassigned".equals(assigned)) {
                conds.add("t.assigned_to IS NULL");
            }
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(t.ticket_number LIKE ? OR t.subject LIKE ? OR t.description LIKE ? OR t.requester_name LIKE ? OR t.requester_iin LIKE ? OR t.application_number LIKE ?)");
            for (int i = 0; i < 6; i++) params.add(like);
        }

        String internalCond = agent ? "" : " AND m.is_internal = 0";

        return db.inTransaction(conn -> {
            List<Map<String, Object>> rows = db.queryListParams(
                    conn,
                    """
                    SELECT t.*,
                           (SELECT COUNT(*) FROM support_messages m WHERE m.ticket_id = t.id %s) AS messages_count,
                           (SELECT COUNT(*) FROM support_messages m
                            WHERE m.ticket_id = t.id %s
                              AND m.sender_id != ?
                              AND m.id > COALESCE((SELECT r.last_read_message_id FROM support_ticket_reads r WHERE r.user_id = ? AND r.ticket_id = t.id), 0)
                           ) AS unread_count,
                           (SELECT m.body FROM support_messages m WHERE m.ticket_id = t.id %s ORDER BY m.id DESC LIMIT 1) AS last_message_preview,
                           (SELECT m.attachment_name FROM support_messages m WHERE m.ticket_id = t.id %s ORDER BY m.id DESC LIMIT 1) AS last_message_attachment,
                           (SELECT m.created_at FROM support_messages m WHERE m.ticket_id = t.id %s ORDER BY m.id DESC LIMIT 1) AS last_message_at
                    FROM support_tickets t
                    WHERE %s
                    ORDER BY
                        CASE t.status
                            WHEN 'open' THEN 1
                            WHEN 'in_progress' THEN 2
                            WHEN 'waiting_user' THEN 3
                            WHEN 'resolved' THEN 4
                            WHEN 'closed' THEN 5
                            ELSE 6
                        END,
                        CASE t.priority
                            WHEN 'critical' THEN 1
                            WHEN 'high' THEN 2
                            WHEN 'normal' THEN 3
                            WHEN 'low' THEN 4
                            ELSE 5
                        END,
                        t.updated_at DESC, t.id DESC
                    """.formatted(internalCond, internalCond, internalCond, internalCond, internalCond, String.join(" AND ", conds)),
                    params
            );

            for (Map<String, Object> r : rows) {
                String rr = str(r.get("requester_role"));
                r.put("requester_role_label_ru", AuthService.ROLE_LABELS_RU.getOrDefault(rr, rr));
                r.put("requester_role_label_kz", AuthService.ROLE_LABELS_KZ.getOrDefault(rr, rr));
            }

            // Status counts scoped to agent vs requester
            String scopeSql = agent ? "1=1" : "requester_id = ?";
            List<Object> scopeParams = agent ? List.of() : List.of(uid);
            List<Map<String, Object>> statusRows = db.queryListParams(
                    conn,
                    "SELECT status, COUNT(*) AS cnt FROM support_tickets WHERE " + scopeSql + " GROUP BY status",
                    scopeParams
            );
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("open", 0L);
            counts.put("in_progress", 0L);
            counts.put("waiting_user", 0L);
            counts.put("resolved", 0L);
            counts.put("closed", 0L);
            long total = 0L;
            for (Map<String, Object> sr : statusRows) {
                long c = asLong(sr.get("cnt"));
                counts.put(str(sr.get("status")), c);
                total += c;
            }
            counts.put("total", total);
            long unassigned = agent
                    ? db.queryLong(conn, "SELECT COUNT(*) FROM support_tickets WHERE assigned_to IS NULL AND status NOT IN ('resolved', 'closed')")
                    : 0L;
            counts.put("unassigned", unassigned);

            long totalUnread = 0L;
            for (Map<String, Object> r : rows) {
                totalUnread += asLong(r.get("unread_count")) != null ? asLong(r.get("unread_count")) : 0L;
            }
            counts.put("total_unread", totalUnread);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("items", rows);
            resp.put("counts", counts);
            resp.put("is_support_agent", agent);
            return resp;
        });
    }

    @PostMapping(value = "/support/tickets", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> createTicketJson(
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        return createTicketInternal(
                user,
                str(payload.get("subject")),
                str(payload.get("description")),
                str(payload.getOrDefault("category", "ecp")),
                str(payload.getOrDefault("priority", "normal")),
                asLong(payload.get("application_id")),
                str(payload.get("tech_context")),
                null
        );
    }

    @PostMapping(value = "/support/tickets", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> createTicketMultipart(
            @RequestParam("subject") String subject,
            @RequestParam("description") String description,
            @RequestParam(value = "category", defaultValue = "ecp") String category,
            @RequestParam(value = "priority", defaultValue = "normal") String priority,
            @RequestParam(value = "application_id", required = false) Long applicationId,
            @RequestParam(value = "tech_context", defaultValue = "") String techContext,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        return createTicketInternal(user, subject, description, category, priority, applicationId, techContext, file);
    }

    private Map<String, Object> createTicketInternal(
            Map<String, Object> user,
            String rawSubject,
            String rawDesc,
            String rawCat,
            String rawPrio,
            Long applicationId,
            String rawTechContext,
            MultipartFile file
    ) throws IOException {
        String subject = rawSubject.trim();
        String description = rawDesc.trim();
        if (subject.length() < 3) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите тему обращения (минимум 3 символа)");
        }
        if (description.length() < 5) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Опишите техническую проблему подробнее (минимум 5 символов)");
        }
        String category = VALID_CATEGORIES.contains(rawCat) ? rawCat : "other";
        String priority = VALID_PRIORITIES.contains(rawPrio) ? rawPrio : "normal";
        String techContext = rawTechContext != null ? rawTechContext.trim() : "";

        byte[] fileBytes = null;
        String origName = "";
        if (file != null && !file.isEmpty()) {
            fileBytes = file.getBytes();
            if (fileBytes.length > MediaService.MAX_ATTACHMENT_BYTES) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Максимальный размер вложения — 150 МБ");
            }
            origName = file.getOriginalFilename() != null ? Path.of(file.getOriginalFilename()).getFileName().toString() : "screenshot.bin";
        }
        final byte[] fBytes = fileBytes;
        final String fOrigName = origName;

        return db.inTransaction(conn -> {
            String appNum = "";
            Long resolvedAppId = null;
            if (applicationId != null) {
                Map<String, Object> appRow = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
                if (appRow == null) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "Указанная заявка не найдена");
                }
                auth.checkApplicationAccess(user, appRow);
                resolvedAppId = applicationId;
                appNum = str(appRow.get("application_number"));
            }

            int year = LocalDate.now().getYear();
            int seq = db.nextSequence(conn, "sup_" + year);
            String ticketNumber = String.format("SUP-%d-%05d", year, seq);
            String now = DatabaseService.utcNow();
            long uid = asLong(user.get("id"));
            String reqOrg = resolveRequesterOrg(user);

            long ticketId = db.insert(
                    conn,
                    """
                    INSERT INTO support_tickets (
                        ticket_number, requester_id, requester_name, requester_role, requester_iin, requester_org,
                        application_id, application_number, category, priority, subject, description,
                        status, tech_context, created_at, updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'open', ?, ?, ?)
                    """,
                    ticketNumber, uid, str(user.get("full_name")), str(user.get("role")),
                    str(user.get("iin")), reqOrg,
                    resolvedAppId, appNum, category, priority, subject, description,
                    techContext, now, now
            );

            String storedPath = "";
            long fileSize = 0L;
            if (fBytes != null) {
                storedPath = writeAttachmentFile("sup_" + ticketId, fOrigName, fBytes);
                fileSize = fBytes.length;
            }

            long firstMsgId = db.insert(
                    conn,
                    """
                    INSERT INTO support_messages (
                        ticket_id, sender_id, sender_name, sender_role, is_internal,
                        body, attachment_name, attachment_path, attachment_size, created_at
                    )
                    VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, ?)
                    """,
                    ticketId, uid, str(user.get("full_name")), str(user.get("role")),
                    description, fOrigName, storedPath, fileSize, now
            );

            db.update(
                    conn,
                    """
                    INSERT INTO support_ticket_reads (user_id, ticket_id, last_read_message_id, updated_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(user_id, ticket_id)
                    DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                  updated_at = excluded.updated_at
                    """,
                    uid, ticketId, firstMsgId, now
            );

            db.logAudit(
                    conn, user, "CREATE_SUPPORT_TICKET", "support_ticket", ticketNumber,
                    "Создано обращение в техподдержку [" + category + "/" + priority + "]: " + subject
            );
            return Map.of("ticket", db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId));
        });
    }

    @GetMapping("/support/tickets/{ticketId}")
    public Map<String, Object> getTicketDetail(
            @PathVariable long ticketId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        boolean agent = isSupportAgent(user);

        return db.inTransaction(conn -> {
            Map<String, Object> ticket = db.queryOne(
                    conn,
                    """
                    SELECT t.*,
                           u.email AS requester_email, u.phone AS requester_phone,
                           u.entity_type AS requester_entity_type, u.org_bin AS requester_org_bin,
                           u.certificate_serial AS requester_cert_serial,
                           u.certificate_valid_to AS requester_cert_valid_to,
                           u.is_active AS requester_is_active,
                           (SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.expires_at > ?) AS requester_active_sessions,
                           a.title AS application_title, a.status AS application_status
                    FROM support_tickets t
                    LEFT JOIN users u ON u.id = t.requester_id
                    LEFT JOIN applications a ON a.id = t.application_id
                    WHERE t.id = ?
                    """,
                    DatabaseService.utcNow(), ticketId
            );
            if (ticket == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Обращение в техподдержку не найдено");
            }
            if (!agent && !Objects.equals(asLong(ticket.get("requester_id")), uid)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Доступ запрещён: это обращение другого пользователя");
            }
            String reqRole = str(ticket.get("requester_role"));
            ticket.put("requester_role_label_ru", AuthService.ROLE_LABELS_RU.getOrDefault(reqRole, reqRole));
            ticket.put("requester_role_label_kz", AuthService.ROLE_LABELS_KZ.getOrDefault(reqRole, reqRole));

            String msgSql = agent
                    ? "SELECT id, ticket_id, sender_id, sender_name, sender_role, is_internal, body, attachment_name, attachment_size, created_at FROM support_messages WHERE ticket_id = ? ORDER BY id ASC"
                    : "SELECT id, ticket_id, sender_id, sender_name, sender_role, is_internal, body, attachment_name, attachment_size, created_at FROM support_messages WHERE ticket_id = ? AND is_internal = 0 ORDER BY id ASC";
            List<Map<String, Object>> messages = db.queryList(conn, msgSql, ticketId);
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
                        INSERT INTO support_ticket_reads (user_id, ticket_id, last_read_message_id, updated_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(user_id, ticket_id)
                        DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                      updated_at = excluded.updated_at
                        """,
                        uid, ticketId, maxId, DatabaseService.utcNow()
                );
            }

            List<Map<String, Object>> agents = agent
                    ? db.queryList(
                    conn,
                    "SELECT id, full_name, role, position, email, phone FROM users WHERE role IN ('tech_support', 'sys_admin') AND is_active = 1 ORDER BY CASE role WHEN 'tech_support' THEN 1 ELSE 2 END, id"
            )
                    : List.of();

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ticket", ticket);
            resp.put("messages", messages);
            resp.put("support_agents", agents);
            resp.put("is_support_agent", agent);
            return resp;
        });
    }

    @PostMapping(value = "/support/tickets/{ticketId}/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> sendTicketMessageJson(
            @PathVariable long ticketId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        boolean isInternal = Boolean.TRUE.equals(payload.get("is_internal")) || "1".equals(str(payload.get("is_internal")));
        String nextStatus = str(payload.get("set_status")).trim();
        return saveTicketMessage(user, ticketId, str(payload.get("body")).trim(), isInternal, nextStatus, null);
    }

    @PostMapping(value = "/support/tickets/{ticketId}/messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> sendTicketMessageMultipart(
            @PathVariable long ticketId,
            @RequestParam(value = "body", defaultValue = "") String body,
            @RequestParam(value = "is_internal", defaultValue = "false") boolean isInternal,
            @RequestParam(value = "set_status", defaultValue = "") String nextStatus,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        return saveTicketMessage(user, ticketId, body.trim(), isInternal, nextStatus.trim(), file);
    }

    private Map<String, Object> saveTicketMessage(
            Map<String, Object> user,
            long ticketId,
            String body,
            boolean requestedInternal,
            String requestedStatus,
            MultipartFile file
    ) throws IOException {
        boolean agent = isSupportAgent(user);
        boolean isInternal = agent && requestedInternal;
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
            Map<String, Object> ticket = db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId);
            if (ticket == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Обращение не найдено");
            }
            long uid = asLong(user.get("id"));
            if (!agent && !Objects.equals(asLong(ticket.get("requester_id")), uid)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Доступ запрещён");
            }

            String storedPath = "";
            long fileSize = 0L;
            if (fBytes != null) {
                storedPath = writeAttachmentFile("sup_" + ticketId, fOrigName, fBytes);
                fileSize = fBytes.length;
            }

            String now = DatabaseService.utcNow();
            long msgId = db.insert(
                    conn,
                    """
                    INSERT INTO support_messages (
                        ticket_id, sender_id, sender_name, sender_role, is_internal,
                        body, attachment_name, attachment_path, attachment_size, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    ticketId, uid, str(user.get("full_name")), str(user.get("role")),
                    isInternal ? 1 : 0, finalBody, fOrigName, storedPath, fileSize, now
            );

            // Автоматическое обновление статуса и назначенного специалиста
            String curStatus = str(ticket.get("status"));
            String newStatus = curStatus;
            Long newAssignedTo = asLong(ticket.get("assigned_to"));
            String newAssignedName = str(ticket.get("assigned_name"));

            if (agent && !isInternal) {
                if (newAssignedTo == null) {
                    newAssignedTo = uid;
                    newAssignedName = str(user.get("full_name"));
                }
                if (!requestedStatus.isEmpty() && VALID_STATUSES.contains(requestedStatus)) {
                    newStatus = requestedStatus;
                } else if ("open".equals(curStatus)) {
                    newStatus = "in_progress";
                }
            } else if (!agent) {
                if ("waiting_user".equals(curStatus) || "resolved".equals(curStatus)) {
                    newStatus = newAssignedTo != null ? "in_progress" : "open";
                }
            }

            String resolvedAt = str(ticket.get("resolved_at"));
            if (("resolved".equals(newStatus) || "closed".equals(newStatus)) && resolvedAt.isEmpty()) {
                resolvedAt = now;
            } else if (!"resolved".equals(newStatus) && !"closed".equals(newStatus)) {
                resolvedAt = "";
            }

            db.update(
                    conn,
                    """
                    UPDATE support_tickets
                    SET status = ?, assigned_to = ?, assigned_name = ?, updated_at = ?, resolved_at = ?
                    WHERE id = ?
                    """,
                    newStatus, newAssignedTo, newAssignedName, now, resolvedAt, ticketId
            );

            db.update(
                    conn,
                    """
                    INSERT INTO support_ticket_reads (user_id, ticket_id, last_read_message_id, updated_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(user_id, ticket_id)
                    DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                  updated_at = excluded.updated_at
                    """,
                    uid, ticketId, msgId, now
            );

            String auditSnippet = !finalBody.isEmpty()
                    ? (finalBody.length() > 80 ? finalBody.substring(0, 80) + "..." : finalBody)
                    : ("Вложение: " + fOrigName);
            db.logAudit(
                    conn, user, "SUPPORT_MESSAGE", "support_ticket", ticket.get("ticket_number"),
                    (isInternal ? "[Внутренняя заметка] " : "Ответ в тикете: ") + auditSnippet
            );

            Map<String, Object> savedMsg = db.queryOne(
                    conn,
                    "SELECT id, ticket_id, sender_id, sender_name, sender_role, is_internal, body, attachment_name, attachment_size, created_at FROM support_messages WHERE id = ?",
                    msgId
            );
            String sr = str(savedMsg.get("sender_role"));
            savedMsg.put("sender_role_label_ru", AuthService.ROLE_LABELS_RU.getOrDefault(sr, sr));
            savedMsg.put("sender_role_label_kz", AuthService.ROLE_LABELS_KZ.getOrDefault(sr, sr));
            media.enrichMessageMedia(savedMsg);

            return Map.of(
                    "message", savedMsg,
                    "ticket", db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId)
            );
        });
    }

    @GetMapping("/support/tickets/{ticketId}/messages/{messageId}/attachment")
    public ResponseEntity<Resource> downloadSupportAttachment(
            @PathVariable long ticketId,
            @PathVariable long messageId,
            @RequestParam(value = "inline", defaultValue = "false") boolean inline,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        boolean agent = isSupportAgent(user);

        Map<String, Object> msg = db.inTransaction(conn -> {
            Map<String, Object> ticket = db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId);
            if (ticket == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Обращение не найдено");
            }
            if (!agent && !Objects.equals(asLong(ticket.get("requester_id")), uid)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Доступ запрещён");
            }
            Map<String, Object> row = db.queryOne(
                    conn,
                    "SELECT * FROM support_messages WHERE id = ? AND ticket_id = ?",
                    messageId, ticketId
            );
            if (row == null || (!agent && asInt(row.get("is_internal")) != 0)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Вложение не найдено");
            }
            if (str(row.get("attachment_path")).isEmpty() || !Files.exists(Path.of(str(row.get("attachment_path"))))) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Файл вложения отсутствует на диске");
            }
            return row;
        });

        return media.buildFileResponse(
                Path.of(str(msg.get("attachment_path"))),
                str(msg.get("attachment_name")),
                inline
        );
    }

    @PostMapping("/support/tickets/{ticketId}/update")
    public Map<String, Object> updateTicket(
            @PathVariable long ticketId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        boolean agent = isSupportAgent(user);

        return db.inTransaction(conn -> {
            Map<String, Object> ticket = db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId);
            if (ticket == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Обращение не найдено");
            }
            boolean isOwner = Objects.equals(asLong(ticket.get("requester_id")), uid);
            if (!agent && !isOwner) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Недостаточно прав для изменения обращения");
            }

            String oldStatus = str(ticket.get("status"));
            String newStatus = oldStatus;
            String newPriority = str(ticket.get("priority"));
            String newCategory = str(ticket.get("category"));
            Long newAssignedTo = asLong(ticket.get("assigned_to"));
            String newAssignedName = str(ticket.get("assigned_name"));
            String newResolution = str(ticket.get("resolution_summary"));

            List<String> changes = new ArrayList<>();

            if (payload.containsKey("status")) {
                String reqSt = str(payload.get("status")).trim();
                if (!VALID_STATUSES.contains(reqSt)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Некорректный статус обращения");
                }
                if (!agent && !"closed".equals(reqSt) && !"open".equals(reqSt)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "Пользователь может только закрыть или переоткрыть своё обращение");
                }
                if (!reqSt.equals(oldStatus)) {
                    newStatus = reqSt;
                    changes.add("Статус изменён: «" + statusLabelRu(oldStatus) + "» → «" + statusLabelRu(newStatus) + "»");
                }
            }

            if (agent) {
                if (Boolean.TRUE.equals(payload.get("take"))) {
                    newAssignedTo = uid;
                    newAssignedName = str(user.get("full_name"));
                    if ("open".equals(newStatus)) {
                        newStatus = "in_progress";
                    }
                    changes.add("Обращение принято в работу специалистом " + newAssignedName);
                } else if (payload.containsKey("assigned_to")) {
                    Long targetAgentId = asLong(payload.get("assigned_to"));
                    if (targetAgentId == null) {
                        newAssignedTo = null;
                        newAssignedName = "";
                        changes.add("Назначение снято");
                    } else {
                        Map<String, Object> targetAgent = db.queryOne(
                                conn,
                                "SELECT id, full_name FROM users WHERE id = ? AND role IN ('tech_support', 'sys_admin') AND is_active = 1",
                                targetAgentId
                        );
                        if (targetAgent == null) {
                            throw new ApiException(HttpStatus.NOT_FOUND, "Специалист техподдержки не найден");
                        }
                        newAssignedTo = targetAgentId;
                        newAssignedName = str(targetAgent.get("full_name"));
                        changes.add("Назначен специалист: " + newAssignedName);
                    }
                }

                if (payload.containsKey("priority")) {
                    String reqP = str(payload.get("priority")).trim();
                    if (VALID_PRIORITIES.contains(reqP) && !reqP.equals(newPriority)) {
                        newPriority = reqP;
                        changes.add("Приоритет изменён на «" + reqP + "»");
                    }
                }
                if (payload.containsKey("category")) {
                    String reqC = str(payload.get("category")).trim();
                    if (VALID_CATEGORIES.contains(reqC) && !reqC.equals(newCategory)) {
                        newCategory = reqC;
                    }
                }
                if (payload.containsKey("resolution_summary")) {
                    String resTxt = str(payload.get("resolution_summary")).trim();
                    newResolution = resTxt;
                    if (!resTxt.isEmpty()) {
                        changes.add("Итог решения: " + resTxt);
                    }
                }
            }

            String now = DatabaseService.utcNow();
            String resolvedAt = str(ticket.get("resolved_at"));
            if (("resolved".equals(newStatus) || "closed".equals(newStatus)) && resolvedAt.isEmpty()) {
                resolvedAt = now;
            } else if (!"resolved".equals(newStatus) && !"closed".equals(newStatus)) {
                resolvedAt = "";
            }

            db.update(
                    conn,
                    """
                    UPDATE support_tickets
                    SET status = ?, priority = ?, category = ?, assigned_to = ?, assigned_name = ?,
                        resolution_summary = ?, updated_at = ?, resolved_at = ?
                    WHERE id = ?
                    """,
                    newStatus, newPriority, newCategory, newAssignedTo, newAssignedName,
                    newResolution, now, resolvedAt, ticketId
            );

            if (!changes.isEmpty()) {
                String summaryLine = String.join(". ", changes);
                long msgId = db.insert(
                        conn,
                        """
                        INSERT INTO support_messages (
                            ticket_id, sender_id, sender_name, sender_role, is_internal, body, created_at
                        )
                        VALUES (?, ?, ?, ?, 0, ?, ?)
                        """,
                        ticketId, uid, str(user.get("full_name")), str(user.get("role")),
                        "[Система] " + summaryLine, now
                );
                db.update(
                        conn,
                        """
                        INSERT INTO support_ticket_reads (user_id, ticket_id, last_read_message_id, updated_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(user_id, ticket_id)
                        DO UPDATE SET last_read_message_id = MAX(last_read_message_id, excluded.last_read_message_id),
                                      updated_at = excluded.updated_at
                        """,
                        uid, ticketId, msgId, now
                );
                db.logAudit(conn, user, "UPDATE_SUPPORT_TICKET", "support_ticket", ticket.get("ticket_number"), summaryLine);
            }

            return Map.of("ticket", db.queryOne(conn, "SELECT * FROM support_tickets WHERE id = ?", ticketId));
        });
    }

    // ==================== TECHNICAL DIAGNOSTICS (TECH SUPPORT ACCOUNT TOOLS) ====================

    @GetMapping("/support/diagnostics")
    public Map<String, Object> getTechnicalDiagnostics(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("tech_support", "sys_admin"));

        return db.inTransaction(conn -> {
            String now = DatabaseService.utcNow();
            long dbSize = Files.exists(db.getDbPath()) ? Files.size(db.getDbPath()) : 0L;
            long uploadsCount = countFiles(db.getUploadsDir());
            long generatedCount = countFiles(db.getGeneratedDir());
            long keysCount = countFiles(db.getKeysDir());

            long activeSessions = db.queryLong(conn, "SELECT COUNT(*) FROM sessions WHERE expires_at > ?", now);
            long totalUsers = db.queryLong(conn, "SELECT COUNT(*) FROM users");
            long inactiveUsers = db.queryLong(conn, "SELECT COUNT(*) FROM users WHERE is_active = 0");
            long portalQueued = db.queryLong(conn, "SELECT COUNT(*) FROM portal_outbox WHERE status = 'queued'");
            long portalFailed = db.queryLong(conn, "SELECT COUNT(*) FROM portal_outbox WHERE status = 'failed'");
            long portalDelivered = db.queryLong(conn, "SELECT COUNT(*) FROM portal_outbox WHERE status = 'delivered'");
            long openTickets = db.queryLong(conn, "SELECT COUNT(*) FROM support_tickets WHERE status = 'open'");
            long inProgressTickets = db.queryLong(conn, "SELECT COUNT(*) FROM support_tickets WHERE status = 'in_progress'");
            long criticalTickets = db.queryLong(conn, "SELECT COUNT(*) FROM support_tickets WHERE priority = 'critical' AND status NOT IN ('resolved', 'closed')");

            List<Map<String, Object>> users = db.queryList(
                    conn,
                    """
                    SELECT u.id, u.full_name, u.iin, u.entity_type, u.org_name, u.org_bin, u.role, u.position,
                           u.is_active, u.certificate_serial, u.certificate_valid_to, u.demo_p12_path,
                           u.email, u.phone,
                           (SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.expires_at > ?) AS active_sessions
                    FROM users u
                    ORDER BY u.is_active ASC, u.role, u.id
                    """,
                    now
            );
            for (Map<String, Object> u : users) {
                auth.enrichRoleLabels(u);
                String p12Path = str(u.get("demo_p12_path"));
                u.put("has_p12", !p12Path.isEmpty() && Files.exists(Path.of(p12Path)));
                u.remove("demo_p12_path");
            }

            List<Map<String, Object>> portalPending = db.queryList(
                    conn,
                    """
                    SELECT p.id, p.correlation_id, p.event_type, p.status, p.attempts, p.last_error, p.created_at,
                           a.application_number, a.title AS application_title
                    FROM portal_outbox p
                    JOIN applications a ON a.id = p.application_id
                    WHERE p.status != 'delivered'
                    ORDER BY p.id DESC
                    LIMIT 25
                    """
            );

            Map<String, Object> health = new LinkedHashMap<>();
            health.put("storage_ok", Files.isDirectory(db.getUploadsDir()) && Files.isDirectory(db.getGeneratedDir()));
            health.put("db_size_bytes", dbSize);
            health.put("uploads_count", uploadsCount);
            health.put("generated_count", generatedCount);
            health.put("keys_count", keysCount);
            health.put("active_sessions", activeSessions);
            health.put("total_users", totalUsers);
            health.put("inactive_users", inactiveUsers);
            health.put("portal_queued", portalQueued);
            health.put("portal_failed", portalFailed);
            health.put("portal_delivered", portalDelivered);
            health.put("open_tickets", openTickets);
            health.put("in_progress_tickets", inProgressTickets);
            health.put("critical_tickets", criticalTickets);
            health.put("java_version", System.getProperty("java.version"));
            health.put("server_time_utc", now);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("health", health);
            resp.put("users", users);
            resp.put("portal_pending", portalPending);
            return resp;
        });
    }

    @PostMapping("/support/diagnostics/users/{userId}/reset-sessions")
    public Map<String, Object> resetUserSessions(
            @PathVariable long userId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("tech_support", "sys_admin"));

        return db.inTransaction(conn -> {
            Map<String, Object> target = db.queryOne(conn, "SELECT id, full_name, iin FROM users WHERE id = ?", userId);
            if (target == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Пользователь не найден");
            }
            int removed = db.update(conn, "DELETE FROM sessions WHERE user_id = ?", userId);
            db.logAudit(
                    conn, user, "SUPPORT_RESET_SESSIONS", "user", userId,
                    "Техподдержка сбросила активные сессии пользователя " + target.get("full_name") + " (удалено: " + removed + ")"
            );
            return Map.of("ok", true, "removed_sessions", removed);
        });
    }

    @PostMapping("/support/diagnostics/users/{userId}/toggle-active")
    public Map<String, Object> toggleUserActive(
            @PathVariable long userId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("tech_support", "sys_admin"));

        if (Objects.equals(asLong(user.get("id")), userId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Нельзя деактивировать собственную учётную запись");
        }

        return db.inTransaction(conn -> {
            Map<String, Object> target = db.queryOne(conn, "SELECT id, full_name, role, is_active FROM users WHERE id = ?", userId);
            if (target == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Пользователь не найден");
            }
            if ("sys_admin".equals(str(target.get("role"))) && !"sys_admin".equals(str(user.get("role")))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Нельзя изменять статус системного администратора");
            }
            int nextActive = asInt(target.get("is_active")) == 1 ? 0 : 1;
            db.update(conn, "UPDATE users SET is_active = ? WHERE id = ?", nextActive, userId);
            if (nextActive == 0) {
                db.update(conn, "DELETE FROM sessions WHERE user_id = ?", userId);
            }
            db.logAudit(
                    conn, user, "SUPPORT_TOGGLE_USER", "user", userId,
                    (nextActive == 1 ? "Активирована" : "Деактивирована") + " учётная запись пользователя " + target.get("full_name")
            );
            return Map.of("ok", true, "is_active", nextActive);
        });
    }

    @PostMapping("/support/diagnostics/users/{userId}/reissue-p12")
    public Map<String, Object> reissueUserP12(
            @PathVariable long userId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("tech_support", "sys_admin"));

        return db.inTransaction(conn -> {
            Map<String, Object> target = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", userId);
            if (target == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Пользователь не найден");
            }
            String iin = str(target.get("iin"));
            String orgBin = str(target.get("org_bin"));
            Path p12File = db.getKeysDir().resolve("reissued_" + userId + "_" + iin + ".p12");
            Map<String, String> cert = ecp.generateDemoP12(
                    p12File,
                    str(target.get("full_name")),
                    iin,
                    str(target.get("entity_type")),
                    str(target.get("org_name")),
                    orgBin,
                    "123456"
            );
            db.update(
                    conn,
                    """
                    UPDATE users
                    SET certificate_serial = ?, certificate_issuer = ?, certificate_valid_to = ?,
                        demo_p12_path = ?, demo_p12_password = '123456'
                    WHERE id = ?
                    """,
                    cert.get("serial"), cert.get("issuer"), cert.get("valid_to"), cert.get("path"), userId
            );
            db.logAudit(
                    conn, user, "SUPPORT_REISSUE_P12", "user", userId,
                    "Техподдержка перевыпустила тестовый ключ ЭЦП (.p12) для " + target.get("full_name") + ", серт. № " + cert.get("serial")
            );
            return Map.of(
                    "ok", true,
                    "certificate_serial", cert.get("serial"),
                    "certificate_valid_to", cert.get("valid_to"),
                    "p12_download_url", "/api/auth/demo-keys/" + userId + "/download"
            );
        });
    }

    private String writeAttachmentFile(String prefix, String origName, byte[] bytes) throws IOException {
        int dot = origName.lastIndexOf('.');
        String ext = (dot >= 0 && dot < origName.length() - 1)
                ? origName.substring(dot + 1).toLowerCase().replaceAll("[^a-z0-9]", "")
                : "bin";
        if (ext.isEmpty()) ext = "bin";
        String safeName = prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) + "." + ext;
        Path dest = db.getUploadsDir().resolve(safeName);
        Files.write(dest, bytes);
        return dest.toString();
    }

    private long countFiles(Path dir) {
        if (!Files.isDirectory(dir)) return 0L;
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile).count();
        } catch (IOException e) {
            return 0L;
        }
    }
}
