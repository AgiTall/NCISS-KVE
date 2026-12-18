package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static kz.nciskve.service.DatabaseService.asInt;
import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@RestController
@RequestMapping("/api")
public class DocsController {

    private static final List<String> PLACEHOLDERS = List.of(
            "{{doc_number}}", "{{date_formatted}}", "{{application_number}}", "{{system_uuid}}",
            "{{object_title}}", "{{object_address}}", "{{region}}", "{{project_stage}}", "{{expertise_type}}",
            "{{designer_name}}", "{{designer_bin}}", "{{estimated_cost_formatted}}", "{{contract_amount_formatted}}",
            "{{deadline_days}}", "{{executor_name}}", "{{executor_bin}}", "{{executor_accreditation}}",
            "{{executor_director}}", "{{executor_bank}}", "{{executor_iban}}", "{{executor_bik}}",
            "{{customer_name}}", "{{customer_id_label}}", "{{customer_iin_bin}}", "{{customer_entity_label}}",
            "{{customer_representative}}", "{{customer_bank}}", "{{customer_iban}}",
            "{{contract_number}}", "{{conclusion_number}}", "{{documents_count}}", "{{remarks_closed_count}}",
            "{{remarks_total_count}}", "{{experts_summary}}", "{{completeness_comment}}"
    );

    private final DatabaseService db;
    private final AuthService auth;

    private final kz.nciskve.service.PdfService pdf;

    public DocsController(DatabaseService db, AuthService auth, kz.nciskve.service.PdfService pdf) {
        this.db = db;
        this.auth = auth;
        this.pdf = pdf;
    }

    @GetMapping("/document-types")
    public Map<String, Object> listDocumentTypes(
            @RequestParam(value = "include_inactive", defaultValue = "false") boolean includeInactive,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        auth.getCurrentUser(authHeader, queryToken);
        List<Map<String, Object>> rows = db.inTransaction(conn -> {
            String sql = "SELECT * FROM document_types" + (includeInactive ? "" : " WHERE is_active = 1") + " ORDER BY sort_order ASC, id ASC";
            return db.queryList(conn, sql);
        });
        return Map.of("items", rows);
    }

    @PostMapping("/document-types")
    public Map<String, Object> createDocumentType(
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        String codeClean = str(payload.get("code")).trim().toUpperCase().replace(" ", "_");
        String nameRu = str(payload.get("name_ru")).trim();
        if (codeClean.length() < 2 || codeClean.length() > 40 || nameRu.length() < 2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите код (2-40 символов) и наименование типа документа");
        }
        String nameKz = str(payload.get("name_kz")).trim();
        if (nameKz.isEmpty()) nameKz = nameRu;
        String stage = str(payload.getOrDefault("stage", "application")).trim();
        if (!Set.of("application", "contract_signing", "in_progress", "avr_signing").contains(stage)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Некорректный этап stage");
        }
        int isRequired = toBool(payload.getOrDefault("is_required", true)) ? 1 : 0;
        String allowedFormats = str(payload.getOrDefault("allowed_formats", "pdf,docx,xlsx,dwg,zip,jpg,png")).trim().toLowerCase();
        int maxSizeMb = payload.containsKey("max_size_mb") ? asInt(payload.get("max_size_mb")) : 50;
        if (maxSizeMb < 1 || maxSizeMb > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "max_size_mb должен быть от 1 до 500");
        }
        String description = str(payload.get("description")).trim();
        int sortOrder = payload.containsKey("sort_order") ? asInt(payload.get("sort_order")) : 50;
        final String finalNameKz = nameKz;

        return db.inTransaction(conn -> {
            if (db.queryOne(conn, "SELECT id FROM document_types WHERE code = ?", codeClean) != null) {
                throw new ApiException(HttpStatus.CONFLICT, "Тип документа с кодом '" + codeClean + "' уже существует");
            }
            long dtId = db.insert(
                    conn,
                    """
                    INSERT INTO document_types (
                        code, name_ru, name_kz, stage, is_required, allowed_formats,
                        max_size_mb, description, sort_order, is_active, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                    """,
                    codeClean, nameRu, finalNameKz, stage, isRequired, allowedFormats,
                    maxSizeMb, description, sortOrder, DatabaseService.utcNow()
            );
            db.logAudit(conn, user, "CREATE_DOC_TYPE", "document_type", codeClean, "Добавлен тип документа «" + nameRu + "»");
            return Map.of("item", db.queryOne(conn, "SELECT * FROM document_types WHERE id = ?", dtId));
        });
    }

    @PutMapping("/document-types/{dtId}")
    public Map<String, Object> updateDocumentType(
            @PathVariable long dtId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        return db.inTransaction(conn -> {
            Map<String, Object> e = db.queryOne(conn, "SELECT * FROM document_types WHERE id = ?", dtId);
            if (e == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Тип документа не найден");
            }
            String nameRu = payload.get("name_ru") != null ? str(payload.get("name_ru")).trim() : str(e.get("name_ru"));
            String nameKz = payload.get("name_kz") != null ? str(payload.get("name_kz")).trim() : str(e.get("name_kz"));
            String stage = payload.get("stage") != null ? str(payload.get("stage")).trim() : str(e.get("stage"));
            int isReq = payload.get("is_required") != null ? (toBool(payload.get("is_required")) ? 1 : 0) : asInt(e.get("is_required"));
            String allowed = payload.get("allowed_formats") != null ? str(payload.get("allowed_formats")).trim().toLowerCase() : str(e.get("allowed_formats"));
            int maxMb = payload.get("max_size_mb") != null ? asInt(payload.get("max_size_mb")) : asInt(e.get("max_size_mb"));
            String desc = payload.get("description") != null ? str(payload.get("description")).trim() : str(e.get("description"));
            int sortOrder = payload.get("sort_order") != null ? asInt(payload.get("sort_order")) : asInt(e.get("sort_order"));
            int isActive = payload.get("is_active") != null ? (toBool(payload.get("is_active")) ? 1 : 0) : asInt(e.get("is_active"));

            db.update(
                    conn,
                    """
                    UPDATE document_types
                    SET name_ru=?, name_kz=?, stage=?, is_required=?, allowed_formats=?,
                        max_size_mb=?, description=?, sort_order=?, is_active=?
                    WHERE id=?
                    """,
                    nameRu, nameKz, stage, isReq, allowed, maxMb, desc, sortOrder, isActive, dtId
            );
            db.logAudit(conn, user, "UPDATE_DOC_TYPE", "document_type", e.get("code"), "Обновлён тип документа «" + e.get("name_ru") + "»");
            return Map.of("item", db.queryOne(conn, "SELECT * FROM document_types WHERE id = ?", dtId));
        });
    }

    @DeleteMapping("/document-types/{dtId}")
    public Map<String, Object> archiveDocumentType(
            @PathVariable long dtId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin"));

        db.inTransactionVoid(conn -> {
            Map<String, Object> existing = db.queryOne(conn, "SELECT * FROM document_types WHERE id = ?", dtId);
            if (existing == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Тип документа не найден");
            }
            db.update(conn, "UPDATE document_types SET is_active = 0 WHERE id = ?", dtId);
            db.logAudit(conn, user, "ARCHIVE_DOC_TYPE", "document_type", existing.get("code"), "Архивирован тип документа «" + existing.get("name_ru") + "»");
        });
        return Map.of("ok", true);
    }

    @GetMapping("/document-templates")
    public Map<String, Object> listTemplates(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        auth.getCurrentUser(authHeader, queryToken);
        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryList(conn, "SELECT * FROM document_templates ORDER BY id ASC"));
        return Map.of("items", rows, "placeholders", PLACEHOLDERS);
    }

    @PutMapping("/document-templates/{code}")
    public Map<String, Object> updateTemplate(
            @PathVariable String code,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "signer"));

        String bodyTemplate = str(payload.get("body_template"));
        if (bodyTemplate.length() < 10) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Текст шаблона должен содержать минимум 10 символов");
        }

        return db.inTransaction(conn -> {
            Map<String, Object> row = db.queryOne(conn, "SELECT * FROM document_templates WHERE code = ?", code);
            if (row == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Шаблон документа не найден");
            }
            String nameRu = payload.get("name_ru") != null && !str(payload.get("name_ru")).isBlank()
                    ? str(payload.get("name_ru")).trim() : str(row.get("name_ru"));
            String nameKz = payload.get("name_kz") != null && !str(payload.get("name_kz")).isBlank()
                    ? str(payload.get("name_kz")).trim() : str(row.get("name_kz"));
            db.update(
                    conn,
                    "UPDATE document_templates SET name_ru=?, name_kz=?, body_template=?, updated_at=? WHERE code=?",
                    nameRu, nameKz, bodyTemplate, DatabaseService.utcNow(), code
            );
            db.logAudit(conn, user, "UPDATE_TEMPLATE", "document_template", code, "Изменён шаблон автоматизации «" + code + "»");
            return Map.of("item", db.queryOne(conn, "SELECT * FROM document_templates WHERE code = ?", code));
        });
    }

    @GetMapping("/generated-documents/{genId}/download")
    public ResponseEntity<Resource> downloadGeneratedDocument(
            @PathVariable long genId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        Map<String, Object> gdoc = db.inTransaction(conn -> {
            Map<String, Object> g = db.queryOne(conn, "SELECT * FROM generated_documents WHERE id = ?", genId);
            if (g == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Сформированный документ не найден");
            }
            Map<String, Object> appRow = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", asLong(g.get("application_id")));
            auth.checkApplicationAccess(user, appRow);
            Path path = Path.of(str(g.get("docx_path")));
            if (!Files.exists(path)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Файл .docx не найден на диске");
            }
            db.logAudit(conn, user, "DOWNLOAD_GENERATED_DOC", "generated_document", g.get("doc_number"), "Скачан DOCX " + g.get("doc_number"));
            return g;
        });

        Path path = Path.of(str(gdoc.get("docx_path")));
        String filename = str(gdoc.get("doc_number")) + ".docx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok()
                .headers(headers)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(new FileSystemResource(path));
    }

    @GetMapping("/generated-documents/{genId}/pdf")
    public ResponseEntity<byte[]> downloadGeneratedPdf(
            @PathVariable long genId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        Object[] res = db.inTransaction(conn -> {
            Map<String, Object> g = db.queryOne(conn, "SELECT * FROM generated_documents WHERE id = ?", genId);
            if (g == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Сформированный документ не найден");
            }
            Map<String, Object> appRow = db.queryOne(conn, "SELECT * FROM applications WHERE id = ?", asLong(g.get("application_id")));
            auth.checkApplicationAccess(user, appRow);
            List<Map<String, Object>> sigs = db.queryList(conn, "SELECT * FROM document_signatures WHERE generated_doc_id = ? ORDER BY id ASC", genId);
            db.logAudit(conn, user, "DOWNLOAD_GENERATED_DOC", "generated_document", g.get("doc_number"), "Скачан PDF " + g.get("doc_number"));
            return new Object[]{g, appRow, sigs};
        });
        @SuppressWarnings("unchecked") Map<String, Object> g = (Map<String, Object>) res[0];
        @SuppressWarnings("unchecked") Map<String, Object> appRow = (Map<String, Object>) res[1];
        @SuppressWarnings("unchecked") List<Map<String, Object>> sigs = (List<Map<String, Object>>) res[2];
        byte[] bytes = pdf.render(str(g.get("title")), str(g.get("doc_number")), str(appRow.get("application_number")),
                str(g.get("rendered_text")), str(g.get("sha256_hash")), sigs);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment().filename(str(g.get("doc_number")) + ".pdf", StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).contentType(MediaType.APPLICATION_PDF).body(bytes);
    }

    private static boolean toBool(Object o) {
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o));
    }
}
