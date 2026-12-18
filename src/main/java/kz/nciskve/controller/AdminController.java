package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static kz.nciskve.service.DatabaseService.asInt;
import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@RestController
@RequestMapping("/api")
public class AdminController {

    private final DatabaseService db;
    private final AuthService auth;

    public AdminController(DatabaseService db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    @GetMapping("/analytics/summary")
    public Map<String, Object> analyticsSummary(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");

        return db.inTransaction(conn -> {
            long totalApps = db.queryLongParams(conn, "SELECT COUNT(*) FROM applications a WHERE " + tf.sql(), tf.params());
            Map<String, Long> byStage = new LinkedHashMap<>();
            for (Map<String, Object> r : db.queryListParams(conn, "SELECT a.status, COUNT(*) AS cnt FROM applications a WHERE " + tf.sql() + " GROUP BY a.status", tf.params())) {
                byStage.put(str(r.get("status")), asLong(r.get("cnt")));
            }
            double totalContractSum = db.queryDoubleParams(conn, "SELECT COALESCE(SUM(a.contract_amount), 0) FROM applications a WHERE " + tf.sql(), tf.params());
            long totalDocs = db.queryLongParams(conn, "SELECT COUNT(*) FROM application_documents d JOIN applications a ON a.id = d.application_id WHERE " + tf.sql(), tf.params());
            long signedDocs = db.queryLongParams(conn, "SELECT COUNT(*) FROM generated_documents g JOIN applications a ON a.id = g.application_id WHERE g.status = 'fully_signed' AND " + tf.sql(), tf.params());
            long openRemarks = db.queryLongParams(conn, "SELECT COUNT(*) FROM remarks r JOIN applications a ON a.id = r.application_id WHERE r.status NOT IN ('accepted','closed') AND " + tf.sql(), tf.params());

            long customersCount = db.queryLong(conn, "SELECT COUNT(*) FROM customers");
            long customersFl = db.queryLong(conn, "SELECT COUNT(*) FROM customers WHERE entity_type='individual'");
            long customersUl = db.queryLong(conn, "SELECT COUNT(*) FROM customers WHERE entity_type='legal'");
            long executorsCount = db.queryLong(conn, "SELECT COUNT(*) FROM executors WHERE status='active'");

            List<Map<String, Object>> orgLoad = db.queryList(
                    conn,
                    """
                    SELECT e.id, e.name, e.region, e.accreditation_no,
                           COUNT(a.id) AS total_cases,
                           SUM(CASE WHEN a.status = 'in_progress' THEN 1 ELSE 0 END) AS active_cases,
                           SUM(CASE WHEN a.status = 'completed' THEN 1 ELSE 0 END) AS completed_cases
                    FROM executors e
                    LEFT JOIN applications a ON a.executor_id = e.id
                    GROUP BY e.id
                    ORDER BY total_cases DESC
                    """
            );

            Map<String, Long> portalStats = new LinkedHashMap<>();
            for (Map<String, Object> r : db.queryListParams(conn, "SELECT p.status, COUNT(*) AS cnt FROM portal_outbox p JOIN applications a ON a.id = p.application_id WHERE " + tf.sql() + " GROUP BY p.status", tf.params())) {
                portalStats.put(str(r.get("status")), asLong(r.get("cnt")));
            }

            Map<String, Object> kpi = new LinkedHashMap<>();
            kpi.put("total_applications", totalApps);
            kpi.put("application", byStage.getOrDefault("application", 0L) + byStage.getOrDefault("revision_required", 0L));
            kpi.put("contract_signing", byStage.getOrDefault("contract_signing", 0L));
            kpi.put("in_progress", byStage.getOrDefault("in_progress", 0L));
            kpi.put("avr_signing", byStage.getOrDefault("avr_signing", 0L));
            kpi.put("completed", byStage.getOrDefault("completed", 0L));
            kpi.put("total_contract_sum", totalContractSum);
            kpi.put("total_documents", totalDocs);
            kpi.put("signed_ecp_documents", signedDocs);
            kpi.put("open_remarks", openRemarks);
            kpi.put("customers_count", customersCount);
            kpi.put("customers_fl", customersFl);
            kpi.put("customers_ul", customersUl);
            kpi.put("executors_count", executorsCount);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("kpi", kpi);
            res.put("by_stage", byStage);
            res.put("org_load", orgLoad);
            res.put("portal_stats", portalStats);
            return res;
        });
    }

    @GetMapping("/audit-logs")
    public Map<String, Object> listAuditLogs(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "limit", defaultValue = "100") int limit,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        int boundedLimit = Math.max(1, Math.min(500, limit));
        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        conds.add("1=1");

        String role = str(user.get("role"));
        if ("customer".equals(role)) {
            conds.add("user_id = ?");
            params.add(user.get("id"));
        } else if (!"sys_admin".equals(role) && !"auditor".equals(role) && !"tech_support".equals(role)) {
            conds.add("(executor_id = ? OR user_id = ?)");
            params.add(user.get("executor_id") != null ? user.get("executor_id") : -1L);
            params.add(user.get("id"));
        }
        if (action != null && !action.isBlank()) {
            conds.add("action = ?");
            params.add(action);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(actor_name LIKE ? OR action LIKE ? OR entity_id LIKE ? OR details LIKE ?)");
            for (int i = 0; i < 4; i++) params.add(like);
        }
        params.add(boundedLimit);

        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryListParams(
                conn,
                "SELECT * FROM audit_logs WHERE " + String.join(" AND ", conds) + " ORDER BY id DESC LIMIT ?",
                params
        ));
        return Map.of("items", rows);
    }

    @GetMapping("/audit-logs/export")
    public ResponseEntity<byte[]> exportAuditCsv(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "auditor", "org_admin", "signer", "tech_support"));

        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        conds.add("1=1");
        String role = str(user.get("role"));
        if (!"sys_admin".equals(role) && !"auditor".equals(role) && !"tech_support".equals(role)) {
            conds.add("executor_id = ?");
            params.add(user.get("executor_id") != null ? user.get("executor_id") : -1L);
        }

        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryListParams(
                conn,
                "SELECT id, created_at, actor_name, actor_role, actor_iin, action, entity_type, entity_id, details FROM audit_logs WHERE "
                        + String.join(" AND ", conds) + " ORDER BY id DESC LIMIT 1000",
                params
        ));

        StringBuilder sb = new StringBuilder("\ufeff");
        sb.append("ID;Время (UTC);Пользователь;Роль;ИИН;Действие;Сущность;ID сущности;Детали\r\n");
        for (Map<String, Object> r : rows) {
            sb.append(csvCell(r.get("id"))).append(';')
                    .append(csvCell(r.get("created_at"))).append(';')
                    .append(csvCell(r.get("actor_name"))).append(';')
                    .append(csvCell(r.get("actor_role"))).append(';')
                    .append(csvCell(r.get("actor_iin"))).append(';')
                    .append(csvCell(r.get("action"))).append(';')
                    .append(csvCell(r.get("entity_type"))).append(';')
                    .append(csvCell(r.get("entity_id"))).append(';')
                    .append(csvCell(r.get("details"))).append("\r\n");
        }

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=ncis_kve_audit_log.csv")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String csvCell(Object val) {
        String s = val == null ? "" : String.valueOf(val);
        if (s.contains(";") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    @GetMapping("/portal-outbox")
    public Map<String, Object> listPortalOutbox(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");
        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryListParams(
                conn,
                """
                SELECT p.*, a.application_number, a.title AS application_title, e.name AS executor_name
                FROM portal_outbox p
                JOIN applications a ON a.id = p.application_id
                JOIN executors e ON e.id = a.executor_id
                WHERE %s
                ORDER BY p.id DESC
                LIMIT 100
                """.formatted(tf.sql()),
                tf.params()
        ));
        return Map.of("items", rows);
    }

    @PostMapping("/portal-outbox/{outboxId}/dispatch")
    public Map<String, Object> dispatchPortalMessage(
            @PathVariable long outboxId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer", "tech_support"));

        return db.inTransaction(conn -> {
            Map<String, Object> row = db.queryOne(conn, "SELECT * FROM portal_outbox WHERE id = ?", outboxId);
            if (row == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Сообщение в очереди Портала не найдено");
            }
            String receipt = "KZ-EPSD-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
            String portalProjId = String.format("EPSD-2026-%05d", asInt(row.get("application_id")));
            String now = DatabaseService.utcNow();
            db.update(
                    conn,
                    """
                    UPDATE portal_outbox
                    SET status = 'delivered', receipt_number = ?, attempts = attempts + 1, last_error = '', sent_at = ?
                    WHERE id = ?
                    """,
                    receipt, now, outboxId
            );
            db.update(
                    conn,
                    "UPDATE applications SET portal_project_id = CASE WHEN portal_project_id = '' THEN ? ELSE portal_project_id END WHERE id = ?",
                    portalProjId, row.get("application_id")
            );
            db.logAudit(
                    conn, user, "PORTAL_DISPATCH", "portal_outbox", row.get("correlation_id"),
                    "Передано в гос. Портал (" + row.get("event_type") + "), квитанция " + receipt
            );
            return Map.of("item", db.queryOne(conn, "SELECT * FROM portal_outbox WHERE id = ?", outboxId));
        });
    }
}
