package kz.nciskve.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import kz.nciskve.service.DocGenService;
import kz.nciskve.service.EcpService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

import static kz.nciskve.service.DatabaseService.*;

@RestController
@RequestMapping("/api/applications")
public class ApplicationsController {

    private static final List<String> WORKFLOW_STAGES = List.of(
            "application", "revision_required", "contract_signing", "in_progress", "avr_signing", "completed"
    );

    private final DatabaseService db;
    private final AuthService auth;
    private final DocGenService docGen;
    private final EcpService ecp;
    private final ObjectMapper objectMapper;

    public ApplicationsController(
            DatabaseService db,
            AuthService auth,
            DocGenService docGen,
            EcpService ecp,
            ObjectMapper objectMapper
    ) {
        this.db = db;
        this.auth = auth;
        this.docGen = docGen;
        this.ecp = ecp;
        this.objectMapper = objectMapper;
    }

    private String queuePortalEvent(Connection conn, long applicationId, String eventType, Map<String, Object> payload) throws Exception {
        String corrId = "PORTAL-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        db.update(
                conn,
                """
                INSERT INTO portal_outbox (application_id, correlation_id, event_type, payload_json, status, created_at)
                VALUES (?, ?, ?, ?, 'queued', ?)
                """,
                applicationId, corrId, eventType, objectMapper.writeValueAsString(payload), DatabaseService.utcNow()
        );
        return corrId;
    }

    @GetMapping
    public Map<String, Object> listApplications(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "executor_id", required = false) Long executorId,
            @RequestParam(value = "customer_id", required = false) Long customerId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");
        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>(tf.params());
        conds.add(tf.sql());

        if (status != null && !status.isBlank() && !"all".equals(status)) {
            conds.add("a.status = ?");
            params.add(status);
        }
        if (executorId != null) {
            conds.add("a.executor_id = ?");
            params.add(executorId);
        }
        if (customerId != null) {
            conds.add("a.customer_id = ?");
            params.add(customerId);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(a.application_number LIKE ? OR a.title LIKE ? OR a.object_address LIKE ? OR a.designer_name LIKE ? OR c.name LIKE ? OR e.name LIKE ?)");
            for (int i = 0; i < 6; i++) params.add(like);
        }

        return db.inTransaction(conn -> {
            List<Map<String, Object>> rows = db.queryListParams(
                    conn,
                    """
                    SELECT a.*,
                           c.name AS customer_name, c.entity_type AS customer_entity_type, c.iin_bin AS customer_iin_bin,
                           e.name AS executor_name, e.bin AS executor_bin,
                           (SELECT COUNT(*) FROM application_documents d WHERE d.application_id = a.id) AS docs_count,
                           (SELECT COUNT(*) FROM remarks r WHERE r.application_id = a.id AND r.status NOT IN ('accepted', 'closed')) AS open_remarks_count,
                           (SELECT COUNT(*) FROM remarks r WHERE r.application_id = a.id) AS total_remarks_count,
                           (SELECT COUNT(*) FROM application_chat_messages cm WHERE cm.application_id = a.id) AS chat_messages_count
                    FROM applications a
                    JOIN customers c ON c.id = a.customer_id
                    JOIN executors e ON e.id = a.executor_id
                    WHERE %s
                    ORDER BY a.id DESC
                    """.formatted(String.join(" AND ", conds)),
                    params
            );

            List<Map<String, Object>> countsRows = db.queryListParams(
                    conn,
                    "SELECT a.status, COUNT(*) AS cnt FROM applications a WHERE " + tf.sql() + " GROUP BY a.status",
                    tf.params()
            );
            Map<String, Long> stageCounts = new LinkedHashMap<>();
            for (String s : WORKFLOW_STAGES) stageCounts.put(s, 0L);
            for (Map<String, Object> cr : countsRows) {
                stageCounts.put(str(cr.get("status")), asLong(cr.get("cnt")));
            }
            return Map.of("items", rows, "stage_counts", stageCounts, "total", rows.size());
        });
    }

    @PostMapping
    public Map<String, Object> createApplication(
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if ("auditor".equals(str(user.get("role"))) || "tech_support".equals(str(user.get("role")))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Данная роль имеет права только на просмотр заявок");
        }

        String title = str(payload.get("title")).trim();
        String objectAddress = str(payload.get("object_address")).trim();
        Long executorId = asLong(payload.get("executor_id"));
        if (title.length() < 3 || objectAddress.length() < 3 || executorId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Заполните наименование объекта, адрес и выберите исполнителя");
        }
        String region = str(payload.getOrDefault("region", "г. Астана")).trim();
        if (region.isEmpty()) region = "г. Астана";
        String designerName = str(payload.get("designer_name")).trim();
        String designerBin = str(payload.get("designer_bin")).trim();
        String projectStage = str(payload.getOrDefault("project_stage", "Рабочий проект (РП)")).trim();
        if (projectStage.isEmpty()) projectStage = "Рабочий проект (РП)";
        String expertiseType = str(payload.getOrDefault("expertise_type", "Комплексная вневедомственная экспертиза")).trim();
        if (expertiseType.isEmpty()) expertiseType = "Комплексная вневедомственная экспертиза";
        double estimatedCost = Math.max(0.0, asDouble(payload.get("estimated_cost")));
        double contractAmount = Math.max(0.0, asDouble(payload.get("contract_amount")));
        int deadlineDays = payload.containsKey("deadline_days") ? asInt(payload.get("deadline_days")) : 30;
        if (deadlineDays < 5 || deadlineDays > 180) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Срок экспертизы должен быть от 5 до 180 рабочих дней");
        }
        String description = str(payload.get("description")).trim();

        final String fRegion = region;
        final String fProjectStage = projectStage;
        final String fExpertiseType = expertiseType;
        final double fContractAmount = (contractAmount <= 0 && estimatedCost > 0)
                ? Math.max(350000.0, Math.round((estimatedCost * 0.008) / 1000.0) * 1000.0)
                : contractAmount;

        return db.inTransaction(conn -> {
            Long customerId;
            if ("customer".equals(str(user.get("role")))) {
                customerId = asLong(user.get("customer_id"));
                if (customerId == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Профиль заказчика не привязан к учётной записи");
                }
            } else {
                customerId = asLong(payload.get("customer_id"));
                if (customerId == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Выберите заказчика из базы данных заказчиков");
                }
            }

            if (db.queryOne(conn, "SELECT id, name FROM customers WHERE id = ?", customerId) == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заказчик не найден в базе данных");
            }
            if (db.queryOne(conn, "SELECT id, name FROM executors WHERE id = ?", executorId) == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Исполнитель не найден в базе данных");
            }

            int year = LocalDate.now().getYear();
            int seqVal = db.nextSequence(conn, "app_" + year);
            String appNumber = String.format("КВЭ-%d-%05d", year, seqVal);
            String sysUuid = UUID.randomUUID().toString();
            String now = DatabaseService.utcNow();

            long appId = db.insert(
                    conn,
                    """
                    INSERT INTO applications (
                        application_number, system_uuid, portal_project_id, title, object_address, region,
                        designer_name, designer_bin, project_stage, expertise_type,
                        estimated_cost, contract_amount, deadline_days, description,
                        customer_id, executor_id, status, completeness_status,
                        created_by, created_at, updated_at
                    )
                    VALUES (?, ?, '', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'application', 'pending', ?, ?, ?)
                    """,
                    appNumber, sysUuid, title, objectAddress, fRegion, designerName, designerBin,
                    fProjectStage, fExpertiseType, estimatedCost, fContractAmount, deadlineDays, description,
                    customerId, executorId, user.get("id"), now, now
            );

            queuePortalEvent(conn, appId, "REGISTER_PROJECT", Map.of(
                    "application_number", appNumber,
                    "system_uuid", sysUuid,
                    "title", title,
                    "executor_id", executorId
            ));
            db.logAudit(conn, user, "CREATE_APPLICATION", "application", appNumber, "Зарегистрирована заявка № " + appNumber + ": " + title);
            return Map.of("application", db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", appId));
        });
    }

    @GetMapping("/{applicationId}")
    public Map<String, Object> getApplicationDetail(
            @PathVariable long applicationId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(
                    conn,
                    """
                    SELECT a.*,
                           c.entity_type AS customer_entity_type, c.name AS customer_name, c.iin_bin AS customer_iin_bin,
                           c.director_name AS customer_director, c.phone AS customer_phone, c.email AS customer_email,
                           c.address AS customer_address, c.bank_name AS customer_bank, c.iban AS customer_iban,
                           e.name AS executor_name, e.bin AS executor_bin, e.accreditation_no AS executor_accreditation,
                           e.director_name AS executor_director, e.phone AS executor_phone, e.email AS executor_email,
                           e.address AS executor_address, e.bank_name AS executor_bank, e.iban AS executor_iban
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

            List<Map<String, Object>> docTypes = db.queryList(conn, "SELECT * FROM document_types WHERE is_active = 1 ORDER BY sort_order, id");
            List<Map<String, Object>> docs = db.queryList(
                    conn,
                    "SELECT * FROM application_documents WHERE application_id = ? ORDER BY doc_type_id, version DESC, id DESC",
                    applicationId
            );

            Set<Long> uploadedTypeIds = new HashSet<>();
            for (Map<String, Object> d : docs) {
                Long dtId = asLong(d.get("doc_type_id"));
                if (dtId != null) uploadedTypeIds.add(dtId);
            }

            List<Map<String, Object>> checklist = new ArrayList<>();
            int reqTotal = 0;
            int reqDone = 0;
            for (Map<String, Object> dt : docTypes) {
                Long dtId = asLong(dt.get("id"));
                List<Map<String, Object>> dtDocs = docs.stream()
                        .filter(d -> Objects.equals(asLong(d.get("doc_type_id")), dtId))
                        .toList();
                boolean isUploaded = uploadedTypeIds.contains(dtId);
                if (asInt(dt.get("is_required")) != 0 && "application".equals(str(dt.get("stage")))) {
                    reqTotal++;
                    if (isUploaded) reqDone++;
                }
                Map<String, Object> item = new LinkedHashMap<>(dt);
                item.put("is_uploaded", isUploaded);
                item.put("latest_version", dtDocs.isEmpty() ? 0 : asInt(dtDocs.get(0).get("version")));
                item.put("files_count", dtDocs.size());
                item.put("latest_doc", dtDocs.isEmpty() ? null : dtDocs.get(0));
                checklist.add(item);
            }

            List<Map<String, Object>> assignments = db.queryList(
                    conn,
                    """
                    SELECT ea.*, u.full_name AS expert_name, u.iin AS expert_iin,
                           u.attestation_no, u.attestation_valid_until, u.expert_sections
                    FROM expert_assignments ea
                    JOIN users u ON u.id = ea.expert_id
                    WHERE ea.application_id = ?
                    ORDER BY ea.id DESC
                    """,
                    applicationId
            );

            List<Map<String, Object>> orgExperts = db.queryList(
                    conn,
                    """
                    SELECT id, full_name, iin, role, position, attestation_no,
                           attestation_valid_until, expert_sections, conflict_orgs
                    FROM users
                    WHERE executor_id = ? AND role IN ('expert', 'group_lead') AND is_active = 1
                    ORDER BY full_name
                    """,
                    appData.get("executor_id")
            );

            List<Map<String, Object>> remarks = db.queryList(
                    conn,
                    """
                    SELECT r.*, d.original_filename AS doc_filename
                    FROM remarks r
                    LEFT JOIN application_documents d ON d.id = r.document_id
                    WHERE r.application_id = ?
                    ORDER BY r.id DESC
                    """,
                    applicationId
            );
            for (Map<String, Object> rem : remarks) {
                rem.put("history", db.queryList(conn, "SELECT * FROM remark_history WHERE remark_id = ? ORDER BY id ASC", rem.get("id")));
            }

            List<Map<String, Object>> genDocs = db.queryList(
                    conn,
                    "SELECT * FROM generated_documents WHERE application_id = ? ORDER BY id DESC",
                    applicationId
            );
            for (Map<String, Object> gd : genDocs) {
                gd.put("signatures", db.queryList(conn, "SELECT * FROM document_signatures WHERE generated_doc_id = ? ORDER BY id ASC", gd.get("id")));
            }

            List<Map<String, Object>> portalEvents = db.queryList(
                    conn,
                    "SELECT * FROM portal_outbox WHERE application_id = ? ORDER BY id DESC",
                    applicationId
            );

            long chatMessagesCount = db.queryLong(
                    conn,
                    "SELECT COUNT(*) FROM application_chat_messages WHERE application_id = ?",
                    applicationId
            );
            Map<String, Object> readRow = db.queryOne(
                    conn,
                    "SELECT last_read_message_id FROM application_chat_reads WHERE user_id = ? AND application_id = ?",
                    user.get("id"), applicationId
            );
            long lastReadId = readRow != null ? asLong(readRow.get("last_read_message_id")) : 0L;
            long chatUnreadCount = db.queryLong(
                    conn,
                    "SELECT COUNT(*) FROM application_chat_messages WHERE application_id = ? AND id > ? AND sender_id != ?",
                    applicationId, lastReadId, user.get("id")
            );

            Map<String, Object> completeness = new LinkedHashMap<>();
            completeness.put("required_total", reqTotal);
            completeness.put("required_uploaded", reqDone);
            completeness.put("percent", reqTotal > 0 ? (int) ((reqDone * 100.0) / reqTotal) : 100);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("application", appData);
            resp.put("completeness", completeness);
            resp.put("checklist", checklist);
            resp.put("documents", docs);
            resp.put("assignments", assignments);
            resp.put("org_experts", orgExperts);
            resp.put("remarks", remarks);
            resp.put("generated_documents", genDocs);
            resp.put("portal_events", portalEvents);
            resp.put("chat_messages_count", chatMessagesCount);
            resp.put("chat_unread_count", chatUnreadCount);
            return resp;
        });
    }

    @PostMapping("/{applicationId}/documents")
    public Map<String, Object> uploadApplicationDocument(
            @PathVariable long applicationId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "doc_type_id", required = false) Long docTypeId,
            @RequestParam(value = "doc_type_name", required = false) String docTypeName,
            @RequestParam(value = "classification", defaultValue = "confidential") String classification,
            @RequestParam(value = "notes", defaultValue = "") String notes,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if ("auditor".equals(str(user.get("role"))) || "tech_support".equals(str(user.get("role")))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Данная роль не может загружать файлы заявки");
        }
        byte[] raw = file.getBytes();
        if (raw.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Загруженный файл пуст");
        }
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "file.bin";
        int dot = originalFilename.lastIndexOf('.');
        String ext = (dot >= 0 && dot < originalFilename.length() - 1)
                ? originalFilename.substring(dot + 1).toLowerCase()
                : "bin";

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            String resolvedTypeName = (docTypeName != null && !docTypeName.isBlank()) ? docTypeName.trim() : "Дополнительный документ";
            if (docTypeId != null) {
                Map<String, Object> dt = db.queryOne(conn, "SELECT * FROM document_types WHERE id = ?", docTypeId);
                if (dt == null) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "Указанный тип документа не найден в справочнике");
                }
                resolvedTypeName = str(dt.get("name_ru"));
                String allowedStr = str(dt.get("allowed_formats"));
                Set<String> allowed = new HashSet<>();
                for (String s : allowedStr.split(",")) {
                    if (!s.isBlank()) allowed.add(s.trim().toLowerCase());
                }
                if (!allowed.isEmpty() && !allowed.contains(ext)) {
                    throw new ApiException(
                            HttpStatus.BAD_REQUEST,
                            "Формат '." + ext + "' не разрешён для «" + resolvedTypeName + "». Допустимые: " + allowedStr
                    );
                }
                long maxBytes = (long) asInt(dt.get("max_size_mb")) * 1024L * 1024L;
                if (raw.length > maxBytes) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Превышен максимальный размер файла (" + dt.get("max_size_mb") + " МБ)");
                }
            }

            long mv;
            if (docTypeId != null) {
                mv = db.queryLong(conn, "SELECT COALESCE(MAX(version), 0) FROM application_documents WHERE application_id = ? AND doc_type_id = ?", applicationId, docTypeId);
            } else {
                mv = db.queryLong(conn, "SELECT COALESCE(MAX(version), 0) FROM application_documents WHERE application_id = ? AND doc_type_name = ?", applicationId, resolvedTypeName);
            }
            int version = (int) mv + 1;

            String sha256 = DocGenService.computeBytesSha256(raw);
            String safeName = "app_" + applicationId + "_v" + version + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "." + ext;
            Path dest = db.getUploadsDir().resolve(safeName);
            Files.write(dest, raw);

            String now = DatabaseService.utcNow();
            long docId = db.insert(
                    conn,
                    """
                    INSERT INTO application_documents (
                        application_id, doc_type_id, doc_type_name, original_filename, stored_path,
                        file_format, file_size, sha256_hash, version, classification,
                        uploaded_by, uploaded_by_name, notes, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    applicationId, docTypeId, resolvedTypeName, originalFilename, dest.toString(),
                    ext, raw.length, sha256, version, classification,
                    user.get("id"), str(user.get("full_name")), notes.trim(), now
            );
            db.update(conn, "UPDATE applications SET updated_at = ? WHERE id = ?", now, applicationId);
            db.logAudit(
                    conn, user, "UPLOAD_DOCUMENT", "application_document", docId,
                    "Заявка " + appData.get("application_number") + ": загружен «" + resolvedTypeName + "» (" + originalFilename + ", v" + version + ", SHA-256: " + sha256.substring(0, 12) + "...)"
            );
            return Map.of("document", db.queryOne(conn, "SELECT * FROM application_documents WHERE id = ?", docId));
        });
    }

    @GetMapping("/{applicationId}/documents/{docId}/download")
    public ResponseEntity<Resource> downloadApplicationDocument(
            @PathVariable long applicationId,
            @PathVariable long docId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        Map<String, Object> doc = db.inTransaction(conn -> {
            Map<String, Object> appRow = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appRow == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appRow);
            Map<String, Object> d = db.queryOne(conn, "SELECT * FROM application_documents WHERE id = ? AND application_id = ?", docId, applicationId);
            if (d == null || !Files.exists(Path.of(str(d.get("stored_path"))))) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Файл документа не найден");
            }
            db.logAudit(conn, user, "DOWNLOAD_DOCUMENT", "application_document", docId, "Скачан исходный файл " + d.get("original_filename") + " (v" + d.get("version") + ")");
            return d;
        });

        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment().filename(str(doc.get("original_filename")), StandardCharsets.UTF_8).build());
        return ResponseEntity.ok()
                .headers(headers)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new FileSystemResource(Path.of(str(doc.get("stored_path")))));
    }

    @PostMapping("/{applicationId}/completeness")
    public Map<String, Object> verifyCompleteness(
            @PathVariable long applicationId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        String decision = str(payload.get("decision"));
        if (!"approve".equals(decision) && !"return".equals(decision)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите decision: approve или return");
        }
        String comment = str(payload.get("comment")).trim();
        Double contractAmt = payload.get("contract_amount") != null ? asDouble(payload.get("contract_amount")) : null;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            String now = DatabaseService.utcNow();
            if (contractAmt != null && contractAmt > 0) {
                db.update(conn, "UPDATE applications SET contract_amount = ? WHERE id = ?", contractAmt, applicationId);
            }

            Long uid = asLong(user.get("id"));
            if ("approve".equals(decision)) {
                db.update(
                        conn,
                        """
                        UPDATE applications
                        SET status = 'contract_signing', completeness_status = 'approved',
                            completeness_comment = ?, updated_at = ?
                        WHERE id = ?
                        """,
                        comment.isEmpty() ? "Комплектность подтверждена." : comment, now, applicationId
                );
                Map<String, Object> notice = docGen.generateDocumentForApplication(conn, applicationId, "notice_accept", uid, null);
                Map<String, Object> contract = docGen.generateDocumentForApplication(conn, applicationId, "contract", uid, null);
                queuePortalEvent(conn, applicationId, "STATUS_UPDATE", Map.of(
                        "application_number", appData.get("application_number"),
                        "status", "contract_signing"
                ));
                db.logAudit(
                        conn, user, "APPROVE_COMPLETENESS", "application", appData.get("application_number"),
                        "Комплектность принята. Сформирован Договор " + contract.get("doc_number") + " и уведомление " + notice.get("doc_number") + "."
                );
                return Map.of("status", "contract_signing", "contract", contract, "notice", notice);
            } else {
                db.update(
                        conn,
                        """
                        UPDATE applications
                        SET status = 'revision_required', completeness_status = 'returned',
                            completeness_comment = ?, updated_at = ?
                        WHERE id = ?
                        """,
                        comment.isEmpty() ? "Необходимо загрузить недостающие документы." : comment, now, applicationId
                );
                Map<String, Object> notice = docGen.generateDocumentForApplication(conn, applicationId, "notice_return", uid, null);
                db.logAudit(
                        conn, user, "RETURN_COMPLETENESS", "application", appData.get("application_number"),
                        "Возврат на доукомплектование: " + comment
                );
                return Map.of("status", "revision_required", "notice", notice);
            }
        });
    }

    @PostMapping("/{applicationId}/resubmit")
    public Map<String, Object> resubmitApplication(
            @PathVariable long applicationId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("customer", "sys_admin"));
        db.inTransactionVoid(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);
            db.update(conn, "UPDATE applications SET status = 'application', completeness_status = 'pending', updated_at = ? WHERE id = ?", DatabaseService.utcNow(), applicationId);
            db.logAudit(conn, user, "RESUBMIT_APPLICATION", "application", appData.get("application_number"), "Повторная подача после доукомплектования");
        });
        return Map.of("status", "application");
    }

    @PostMapping("/{applicationId}/experts")
    public Map<String, Object> assignExpert(
            @PathVariable long applicationId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        Long expertId = asLong(payload.get("expert_id"));
        String sectionCode = str(payload.get("section_code")).trim();
        String sectionName = str(payload.get("section_name")).trim();
        if (expertId == null || sectionCode.isEmpty() || sectionName.length() < 2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите эксперта, код и наименование раздела");
        }
        String basis = str(payload.getOrDefault("basis", "Распоряжение руководителя экспертной группы")).trim();
        if (basis.isEmpty()) basis = "Распоряжение руководителя экспертной группы";
        String dueDate = str(payload.get("due_date")).trim();
        if (dueDate.isEmpty()) dueDate = LocalDate.now().plusDays(14).toString();
        final String fBasis = basis;
        final String fDueDate = dueDate;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(
                    conn,
                    """
                    SELECT a.*, c.iin_bin AS customer_iin_bin
                    FROM applications a
                    JOIN customers c ON c.id = a.customer_id
                    WHERE a.id = ?
                    """,
                    applicationId
            );
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            Map<String, Object> expert = db.queryOne(
                    conn,
                    "SELECT * FROM users WHERE id = ? AND executor_id = ? AND is_active = 1",
                    expertId, appData.get("executor_id")
            );
            if (expert == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Эксперт не найден в данной экспертной организации");
            }

            String todayStr = LocalDate.now(ZoneOffset.UTC).toString();
            String attValid = str(expert.get("attestation_valid_until"));
            if (!attValid.isEmpty() && attValid.compareTo(todayStr) < 0) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Назначение заблокировано: срок действия аттестата эксперта " + expert.get("full_name") + " истёк (" + attValid + ")"
                );
            }

            Set<String> conflicts = new HashSet<>();
            for (String s : str(expert.get("conflict_orgs")).split(",")) {
                if (!s.isBlank()) conflicts.add(s.trim());
            }
            String dBin = str(appData.get("designer_bin"));
            String cIinBin = str(appData.get("customer_iin_bin"));
            if ((!dBin.isEmpty() && conflicts.contains(dBin)) || (!cIinBin.isEmpty() && conflicts.contains(cIinBin))) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Конфликт интересов! Эксперт " + expert.get("full_name") + " имеет ограничение по заказчику/проектировщику данного проекта. Назначение запрещено (ТЗ 5.2)."
                );
            }

            long id = db.insert(
                    conn,
                    """
                    INSERT INTO expert_assignments (
                        application_id, expert_id, section_code, section_name, basis,
                        due_date, status, conflict_checked, attestation_checked, assigned_by, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, 'in_review', 1, 1, ?, ?)
                    """,
                    applicationId, expertId, sectionCode, sectionName, fBasis, fDueDate, user.get("id"), DatabaseService.utcNow()
            );
            db.logAudit(
                    conn, user, "ASSIGN_EXPERT", "application", appData.get("application_number"),
                    "Назначен эксперт " + expert.get("full_name") + " по разделу " + sectionCode + " (" + sectionName + ")"
            );
            return Map.of("assignment", db.queryOne(conn, "SELECT * FROM expert_assignments WHERE id = ?", id));
        });
    }

    @PostMapping("/{applicationId}/remarks")
    public Map<String, Object> createRemark(
            @PathVariable long applicationId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "expert", "signer"));

        String sectionName = str(payload.get("section_name")).trim();
        String summary = str(payload.get("summary")).trim();
        if (sectionName.length() < 2 || summary.length() < 5) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите раздел и суть замечания (минимум 5 символов)");
        }
        String status = str(payload.getOrDefault("status", "sent")).trim();
        if (!"prepared".equals(status) && !"sent".equals(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Статус нового замечания: prepared или sent");
        }
        Long docId = asLong(payload.get("document_id"));
        String sheetNode = str(payload.get("sheet_node")).trim();
        String category = str(payload.getOrDefault("category", "Нормативное несоответствие")).trim();
        if (category.isEmpty()) category = "Нормативное несоответствие";
        String normativeBasis = str(payload.get("normative_basis")).trim();
        String dueDate = str(payload.get("due_date")).trim();
        if (dueDate.isEmpty()) dueDate = LocalDate.now().plusDays(7).toString();
        final String fCategory = category;
        final String fDueDate = dueDate;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            int docVersion = 1;
            if (docId != null) {
                Map<String, Object> drow = db.queryOne(conn, "SELECT version FROM application_documents WHERE id = ? AND application_id = ?", docId, applicationId);
                if (drow != null) docVersion = asInt(drow.get("version"));
            }

            String now = DatabaseService.utcNow();
            long remId = db.insert(
                    conn,
                    """
                    INSERT INTO remarks (
                        application_id, section_name, document_id, document_version, sheet_node,
                        category, normative_basis, summary, due_date, status, author_id, author_name,
                        created_at, updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    applicationId, sectionName, docId, docVersion, sheetNode, fCategory, normativeBasis,
                    summary, fDueDate, status, user.get("id"), str(user.get("full_name")), now, now
            );
            db.update(
                    conn,
                    """
                    INSERT INTO remark_history (remark_id, action, old_status, new_status, message, actor_id, actor_name, created_at)
                    VALUES (?, 'created', '', ?, ?, ?, ?, ?)
                    """,
                    remId, status, summary, user.get("id"), str(user.get("full_name")), now
            );
            db.logAudit(conn, user, "CREATE_REMARK", "remark", remId, "Заявка " + appData.get("application_number") + ": замечание по разделу «" + sectionName + "»");
            return Map.of("remark", db.queryOne(conn, "SELECT * FROM remarks WHERE id = ?", remId));
        });
    }

    @PostMapping("/{applicationId}/remarks/{remarkId}/respond")
    public Map<String, Object> respondToRemark(
            @PathVariable long applicationId,
            @PathVariable long remarkId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("customer", "sys_admin"));

        String message = str(payload.get("message")).trim();
        if (message.length() < 3) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите текст ответа на замечание");
        }
        Long attachmentDocId = asLong(payload.get("attachment_doc_id"));

        db.inTransactionVoid(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            Map<String, Object> rem = db.queryOne(conn, "SELECT * FROM remarks WHERE id = ? AND application_id = ?", remarkId, applicationId);
            if (rem == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Замечание не найдено");
            }
            String now = DatabaseService.utcNow();
            db.update(conn, "UPDATE remarks SET status = 'answered', updated_at = ? WHERE id = ?", now, remarkId);
            db.update(
                    conn,
                    """
                    INSERT INTO remark_history (
                        remark_id, action, old_status, new_status, message, attachment_doc_id, actor_id, actor_name, created_at
                    )
                    VALUES (?, 'customer_response', ?, 'answered', ?, ?, ?, ?, ?)
                    """,
                    remarkId, rem.get("status"), message, attachmentDocId, user.get("id"), str(user.get("full_name")), now
            );
            db.logAudit(conn, user, "RESPOND_REMARK", "remark", remarkId, "Ответ заказчика по заявке " + appData.get("application_number"));
        });
        return Map.of("status", "answered");
    }

    @PostMapping("/{applicationId}/remarks/{remarkId}/status")
    public Map<String, Object> updateRemarkStatus(
            @PathVariable long applicationId,
            @PathVariable long remarkId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "expert", "signer"));

        String status = str(payload.get("status")).trim();
        if (!Set.of("prepared", "sent", "answered", "accepted", "rejected", "closed").contains(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Некорректный статус замечания");
        }
        String message = str(payload.get("message")).trim();

        db.inTransactionVoid(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            Map<String, Object> rem = db.queryOne(conn, "SELECT * FROM remarks WHERE id = ? AND application_id = ?", remarkId, applicationId);
            if (rem == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Замечание не найдено");
            }
            String now = DatabaseService.utcNow();
            db.update(conn, "UPDATE remarks SET status = ?, updated_at = ? WHERE id = ?", status, now, remarkId);
            db.update(
                    conn,
                    """
                    INSERT INTO remark_history (
                        remark_id, action, old_status, new_status, message, actor_id, actor_name, created_at
                    )
                    VALUES (?, 'status_change', ?, ?, ?, ?, ?, ?)
                    """,
                    remarkId, rem.get("status"), status,
                    message.isEmpty() ? "Статус изменён на «" + status + "»" : message,
                    user.get("id"), str(user.get("full_name")), now
            );
            db.logAudit(conn, user, "UPDATE_REMARK_STATUS", "remark", remarkId, rem.get("status") + " -> " + status);
        });
        return Map.of("status", status);
    }

    @PostMapping("/{applicationId}/generate-document")
    public Map<String, Object> generateDocEndpoint(
            @PathVariable long applicationId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        String docKind = str(payload.get("doc_kind")).trim();
        if (!Set.of("contract", "avr", "conclusion", "notice_accept", "notice_return").contains(docKind)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Некорректный тип документа doc_kind");
        }
        String customBody = payload.get("custom_body") != null ? str(payload.get("custom_body")) : null;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            if ("conclusion".equals(docKind)) {
                long openCnt = db.queryLong(
                        conn,
                        "SELECT COUNT(*) FROM remarks WHERE application_id = ? AND status NOT IN ('accepted', 'closed')",
                        applicationId
                );
                if (openCnt > 0) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "Нельзя сформировать итоговое заключение: есть незакрытые замечания (" + openCnt + " шт.). Закройте все замечания (ТЗ 5.4)."
                    );
                }
            }

            Map<String, Object> doc = docGen.generateDocumentForApplication(conn, applicationId, docKind, asLong(user.get("id")), customBody);
            db.logAudit(
                    conn, user, "GENERATE_DOCUMENT", "generated_document", doc.get("doc_number"),
                    "Автоматически сформирован документ " + doc.get("doc_number") + " (" + docKind + ") по заявке " + appData.get("application_number")
            );
            return Map.of("document", doc);
        });
    }

    @GetMapping("/{applicationId}/generated-documents/{genId}/verify")
    public Map<String, Object> verifyGeneratedDocument(
            @PathVariable long applicationId,
            @PathVariable long genId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);

        return db.inTransaction(conn -> {
            Map<String, Object> appRow = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appRow == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appRow);

            Map<String, Object> gdoc = db.queryOne(
                    conn,
                    "SELECT * FROM generated_documents WHERE id = ? AND application_id = ?",
                    genId, applicationId
            );
            if (gdoc == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Документ не найден");
            }

            List<Map<String, Object>> sigs = db.queryList(
                    conn,
                    "SELECT * FROM document_signatures WHERE generated_doc_id = ? ORDER BY id",
                    genId
            );

            String storedHash = str(gdoc.get("sha256_hash"));
            String actualHash = DocGenService.computeTextSha256(str(gdoc.get("rendered_text")));
            boolean hashOk = actualHash.equals(storedHash);

            List<Map<String, Object>> results = new ArrayList<>();
            for (Map<String, Object> s : sigs) {
                String certPem = str(s.get("cert_pem"));
                Map<String, Object> res;
                if (certPem.isEmpty()) {
                    res = new LinkedHashMap<>();
                    res.put("valid", false);
                    res.put("reason", "Старая запись без сертификата — криптографически не проверяется (переподпишите документ)");
                } else {
                    res = ecp.verifySignature(str(s.get("doc_sha256")), str(s.get("signature_hex")), certPem);
                    if (Boolean.TRUE.equals(res.get("valid")) && !str(s.get("doc_sha256")).equals(storedHash)) {
                        res.put("valid", false);
                        res.put("reason", "Подпись поставлена под другой версией документа");
                    }
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", s.get("id"));
                entry.put("party_role", s.get("party_role"));
                entry.put("signer_name", s.get("signer_name"));
                entry.put("signer_iin", s.get("signer_iin"));
                entry.put("cert_serial", s.get("cert_serial"));
                entry.put("signed_at", s.get("signed_at"));
                entry.putAll(res);
                results.add(entry);
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("doc_number", gdoc.get("doc_number"));
            out.put("stored_sha256", storedHash);
            out.put("actual_sha256", actualHash);
            out.put("content_intact", hashOk);
            out.put("signatures", results);
            return out;
        });
    }

    @PostMapping("/{applicationId}/generated-documents/{genId}/sign")
    public Map<String, Object> signGeneratedDocument(
            @PathVariable long applicationId,
            @PathVariable long genId,
            @RequestParam(value = "password", defaultValue = "") String password,
            @RequestParam(value = "p12_file", required = false) MultipartFile p12File,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) throws IOException {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if ("auditor".equals(str(user.get("role"))) || "tech_support".equals(str(user.get("role")))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Данная роль не имеет права подписывать документы");
        }

        byte[] p12Bytes = (p12File != null && !p12File.isEmpty()) ? p12File.getBytes() : null;

        return db.inTransaction(conn -> {
            Map<String, Object> appData = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", applicationId);
            if (appData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена");
            }
            auth.checkApplicationAccess(user, appData);

            Map<String, Object> gdocData = db.queryOne(
                    conn,
                    "SELECT * FROM generated_documents WHERE id = ? AND application_id = ?",
                    genId, applicationId
            );
            if (gdocData == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Документ для подписания не найден");
            }
            if ("superseded".equals(str(gdocData.get("status")))) {
                throw new ApiException(HttpStatus.CONFLICT, "Нельзя подписать устаревшую версию документа");
            }

            String docKind = str(gdocData.get("doc_kind"));
            String role = str(user.get("role"));
            String partyRole;
            if ("customer".equals(role)) {
                if ("conclusion".equals(docKind)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "Экспертное заключение подписывается только экспертной организацией");
                }
                partyRole = "customer";
                if (asInt(gdocData.get("customer_signed")) != 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "Документ уже подписан со стороны Заказчика");
                }
            } else {
                if (!Set.of("signer", "org_admin", "group_lead", "sys_admin").contains(role)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "У вашей роли нет полномочий на подписание ЭЦП данного документа");
                }
                partyRole = "conclusion".equals(docKind) ? "signer" : "executor";
                if (asInt(gdocData.get("executor_signed")) != 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "Документ уже подписан со стороны Исполнителя");
                }
            }

            Map<String, Object> uRow = db.queryOne(conn, "SELECT demo_p12_path FROM users WHERE id = ?", user.get("id"));
            Path userP12Path = (uRow != null && !str(uRow.get("demo_p12_path")).isEmpty())
                    ? Path.of(str(uRow.get("demo_p12_path")))
                    : null;

            Map<String, String> sigInfo;
            try {
                sigInfo = ecp.signHashWithP12(
                        str(gdocData.get("sha256_hash")),
                        p12Bytes == null ? userP12Path : null,
                        p12Bytes,
                        password
                );
            } catch (IllegalArgumentException ex) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, ex.getMessage());
            }

            String sigIin = str(sigInfo.get("signer_iin"));
            String userIin = str(user.get("iin"));
            if (!sigIin.isEmpty() && !userIin.isEmpty() && !sigIin.equals(userIin)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "ИИН в сертификате ЭЦП не совпадает с ИИН вошедшего пользователя");
            }
            String sigBin = str(sigInfo.get("signer_bin"));
            String userBin = str(user.get("org_bin"));
            if (!sigBin.isEmpty() && !userBin.isEmpty() && !sigBin.equals(userBin)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "БИН в сертификате ЭЦП не совпадает с БИН организации пользователя");
            }

            String now = DatabaseService.utcNow();
            db.update(
                    conn,
                    """
                    INSERT INTO document_signatures (
                        generated_doc_id, party_role, signer_user_id, signer_name, signer_iin,
                        signer_org, signer_bin, cert_serial, cert_issuer, doc_sha256, signature_hex, signed_at, cert_pem
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    genId,
                    partyRole,
                    user.get("id"),
                    !str(sigInfo.get("signer_name")).isEmpty() ? sigInfo.get("signer_name") : str(user.get("full_name")),
                    !sigIin.isEmpty() ? sigIin : userIin,
                    !str(sigInfo.get("signer_org")).isEmpty() ? sigInfo.get("signer_org") : str(user.get("org_name")),
                    !sigBin.isEmpty() ? sigBin : userBin,
                    sigInfo.get("cert_serial"),
                    sigInfo.get("cert_issuer"),
                    gdocData.get("sha256_hash"),
                    sigInfo.get("signature_hex"),
                    now,
                    sigInfo.get("cert_pem")
            );

            int execSigned = (asInt(gdocData.get("executor_signed")) != 0 || "executor".equals(partyRole) || "signer".equals(partyRole)) ? 1 : 0;
            int custSigned = (asInt(gdocData.get("customer_signed")) != 0 || "customer".equals(partyRole)) ? 1 : 0;

            String newDocStatus;
            if ("conclusion".equals(docKind) || (execSigned == 1 && custSigned == 1)) {
                newDocStatus = "fully_signed";
            } else if (execSigned == 1) {
                newDocStatus = "executor_signed";
            } else {
                newDocStatus = "customer_signed";
            }

            db.update(
                    conn,
                    """
                    UPDATE generated_documents
                    SET executor_signed = ?, customer_signed = ?, status = ?, is_locked = 1
                    WHERE id = ?
                    """,
                    execSigned, custSigned, newDocStatus, genId
            );

            List<Map<String, Object>> allSigs = db.queryList(
                    conn,
                    "SELECT * FROM document_signatures WHERE generated_doc_id = ? ORDER BY id ASC",
                    genId
            );
            docGen.writeDocxDocument(
                    Path.of(str(gdocData.get("docx_path"))),
                    str(gdocData.get("title")),
                    str(gdocData.get("doc_number")),
                    str(appData.get("application_number")),
                    str(gdocData.get("rendered_text")),
                    str(gdocData.get("sha256_hash")),
                    allSigs
            );

            String newAppStatus = str(appData.get("status"));
            Map<String, Object> autoCreatedAvr = null;

            if ("contract".equals(docKind) && "fully_signed".equals(newDocStatus)) {
                newAppStatus = "in_progress";
                db.update(conn, "UPDATE applications SET status = 'in_progress', updated_at = ? WHERE id = ?", now, applicationId);
                queuePortalEvent(conn, applicationId, "STATUS_UPDATE", Map.of(
                        "application_number", appData.get("application_number"),
                        "status", "in_progress",
                        "contract_number", gdocData.get("doc_number")
                ));
            } else if ("conclusion".equals(docKind) && "fully_signed".equals(newDocStatus)) {
                newAppStatus = "avr_signing";
                db.update(conn, "UPDATE applications SET status = 'avr_signing', updated_at = ? WHERE id = ?", now, applicationId);
                queuePortalEvent(conn, applicationId, "SUBMIT_CONCLUSION", Map.of(
                        "application_number", appData.get("application_number"),
                        "conclusion_number", gdocData.get("doc_number"),
                        "sha256", gdocData.get("sha256_hash"),
                        "cert_serial", sigInfo.get("cert_serial")
                ));
                autoCreatedAvr = docGen.generateDocumentForApplication(conn, applicationId, "avr", asLong(user.get("id")), null);
            } else if ("avr".equals(docKind) && "fully_signed".equals(newDocStatus)) {
                newAppStatus = "completed";
                db.update(conn, "UPDATE applications SET status = 'completed', updated_at = ? WHERE id = ?", now, applicationId);
                queuePortalEvent(conn, applicationId, "SUBMIT_AVR", Map.of(
                        "application_number", appData.get("application_number"),
                        "avr_number", gdocData.get("doc_number"),
                        "status", "completed"
                ));
            }

            db.logAudit(
                    conn, user, "SIGN_DOCUMENT_ECP", "generated_document", gdocData.get("doc_number"),
                    "Подписание ЭЦП (" + partyRole + ") документа " + gdocData.get("doc_number")
                            + " (сертификат " + sigInfo.get("cert_serial") + "). Статус дела: " + newAppStatus
            );

            Map<String, Object> updatedDoc = db.queryOne(conn, "SELECT * FROM generated_documents WHERE id = ?", genId);
            updatedDoc.put("signatures", allSigs);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("document", updatedDoc);
            resp.put("application_status", newAppStatus);
            resp.put("auto_created_avr", autoCreatedAvr);
            return resp;
        });
    }
}
