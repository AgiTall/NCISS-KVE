package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import kz.nciskve.service.EcpService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.*;

import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@RestController
@RequestMapping("/api")
public class EntitiesController {

    private final DatabaseService db;
    private final AuthService auth;
    private final EcpService ecp;

    public EntitiesController(DatabaseService db, AuthService auth, EcpService ecp) {
        this.db = db;
        this.auth = auth;
        this.ecp = ecp;
    }

    // ======================== БАЗА ДАННЫХ ЗАКАЗЧИКОВ ========================

    @GetMapping("/customers")
    public Map<String, Object> listCustomers(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "entity_type", required = false) String entityType,
            @RequestParam(value = "region", required = false) String region,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        conds.add("1=1");

        if ("customer".equals(str(user.get("role"))) && user.get("customer_id") != null) {
            conds.add("c.id = ?");
            params.add(user.get("customer_id"));
        }
        if ("individual".equals(entityType) || "legal".equals(entityType)) {
            conds.add("c.entity_type = ?");
            params.add(entityType);
        }
        if (region != null && !region.isBlank()) {
            conds.add("c.region = ?");
            params.add(region);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(c.name LIKE ? OR c.iin_bin LIKE ? OR c.director_name LIKE ? OR c.phone LIKE ? OR c.email LIKE ?)");
            for (int i = 0; i < 5; i++) params.add(like);
        }

        String whereSql = String.join(" AND ", conds);
        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryListParams(
                conn,
                """
                SELECT c.*,
                       (SELECT COUNT(*) FROM applications a WHERE a.customer_id = c.id) AS applications_count,
                       (SELECT COUNT(*) FROM applications a WHERE a.customer_id = c.id AND a.status = 'completed') AS completed_count
                FROM customers c
                WHERE %s
                ORDER BY c.id DESC
                """.formatted(whereSql),
                params
        ));
        return Map.of("items", rows, "total", rows.size());
    }

    @GetMapping("/customers/{customerId}")
    public Map<String, Object> getCustomer(
            @PathVariable long customerId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if ("customer".equals(str(user.get("role"))) && !Objects.equals(asLong(user.get("customer_id")), customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Доступ разрешён только к собственному профилю заказчика");
        }
        return db.inTransaction(conn -> {
            Map<String, Object> row = db.queryOne(conn, "SELECT * FROM customers WHERE id = ?", customerId);
            if (row == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заказчик не найден");
            }
            List<Map<String, Object>> apps = db.queryList(
                    conn,
                    """
                    SELECT a.id, a.application_number, a.title, a.status, a.contract_amount, a.created_at,
                           e.name AS executor_name
                    FROM applications a
                    JOIN executors e ON e.id = a.executor_id
                    WHERE a.customer_id = ?
                    ORDER BY a.id DESC
                    """,
                    customerId
            );
            return Map.of("customer", row, "applications", apps);
        });
    }

    @PostMapping("/customers")
    public Map<String, Object> createCustomer(
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin", "group_lead", "signer"));

        String entityType = str(payload.get("entity_type"));
        String name = str(payload.get("name")).trim();
        String iinBin = str(payload.get("iin_bin")).trim();
        if ((!"individual".equals(entityType) && !"legal".equals(entityType)) || name.length() < 2 || !iinBin.matches("^\\d{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Проверьте тип (individual/legal), наименование и ИИН/БИН (12 цифр)");
        }
        String region = str(payload.getOrDefault("region", "г. Астана")).trim();
        if (region.isEmpty()) region = "г. Астана";
        final String finalRegion = region;

        return db.inTransaction(conn -> {
            if (db.queryOne(conn, "SELECT id FROM customers WHERE iin_bin = ?", iinBin) != null) {
                throw new ApiException(HttpStatus.CONFLICT, "Заказчик с таким ИИН/БИН уже существует в базе");
            }
            long custId = db.insert(
                    conn,
                    """
                    INSERT INTO customers (
                        entity_type, name, iin_bin, director_name, director_iin,
                        region, address, phone, email, bank_name, iban, bik, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    entityType, name, iinBin,
                    str(payload.get("director_name")).trim(),
                    str(payload.get("director_iin")).trim(),
                    finalRegion,
                    str(payload.get("address")).trim(),
                    str(payload.get("phone")).trim(),
                    str(payload.get("email")).trim(),
                    str(payload.get("bank_name")).trim(),
                    str(payload.get("iban")).trim(),
                    str(payload.get("bik")).trim(),
                    DatabaseService.utcNow()
            );
            db.logAudit(conn, user, "CREATE_CUSTOMER", "customer", custId, "Добавлен заказчик " + name + " (" + iinBin + ")");
            return Map.of("customer", db.queryOne(conn, "SELECT * FROM customers WHERE id = ?", custId));
        });
    }

    @PutMapping("/customers/{customerId}")
    public Map<String, Object> updateCustomer(
            @PathVariable long customerId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if ("customer".equals(str(user.get("role")))) {
            if (!Objects.equals(asLong(user.get("customer_id")), customerId)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Нельзя редактировать другого заказчика");
            }
        } else {
            auth.requireRoles(user, Set.of("sys_admin", "org_admin", "signer"));
        }

        String entityType = str(payload.get("entity_type"));
        String name = str(payload.get("name")).trim();
        String iinBin = str(payload.get("iin_bin")).trim();
        if ((!"individual".equals(entityType) && !"legal".equals(entityType)) || name.length() < 2 || !iinBin.matches("^\\d{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Проверьте корректность данных заказчика");
        }
        String region = str(payload.getOrDefault("region", "г. Астана")).trim();
        if (region.isEmpty()) region = "г. Астана";
        final String finalRegion = region;

        return db.inTransaction(conn -> {
            if (db.queryOne(conn, "SELECT id FROM customers WHERE id = ?", customerId) == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Заказчик не найден");
            }
            db.update(
                    conn,
                    """
                    UPDATE customers
                    SET entity_type=?, name=?, iin_bin=?, director_name=?, director_iin=?,
                        region=?, address=?, phone=?, email=?, bank_name=?, iban=?, bik=?
                    WHERE id=?
                    """,
                    entityType, name, iinBin,
                    str(payload.get("director_name")).trim(),
                    str(payload.get("director_iin")).trim(),
                    finalRegion,
                    str(payload.get("address")).trim(),
                    str(payload.get("phone")).trim(),
                    str(payload.get("email")).trim(),
                    str(payload.get("bank_name")).trim(),
                    str(payload.get("iban")).trim(),
                    str(payload.get("bik")).trim(),
                    customerId
            );
            db.logAudit(conn, user, "UPDATE_CUSTOMER", "customer", customerId, "Обновлены реквизиты заказчика " + name);
            return Map.of("customer", db.queryOne(conn, "SELECT * FROM customers WHERE id = ?", customerId));
        });
    }

    // ======================== БАЗА ДАННЫХ ИСПОЛНИТЕЛЕЙ ========================

    @GetMapping("/executors")
    public Map<String, Object> listExecutors(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "region", required = false) String region,
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        auth.getCurrentUser(authHeader, queryToken);
        List<String> conds = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        conds.add("1=1");

        if (region != null && !region.isBlank()) {
            conds.add("e.region = ?");
            params.add(region);
        }
        if (status != null && !status.isBlank()) {
            conds.add("e.status = ?");
            params.add(status);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            conds.add("(e.name LIKE ? OR e.bin LIKE ? OR e.accreditation_no LIKE ? OR e.specializations LIKE ? OR e.director_name LIKE ?)");
            for (int i = 0; i < 5; i++) params.add(like);
        }

        String whereSql = String.join(" AND ", conds);
        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryListParams(
                conn,
                """
                SELECT e.*,
                       (SELECT COUNT(*) FROM users u WHERE u.executor_id = e.id AND u.is_active = 1) AS staff_count,
                       (SELECT COUNT(*) FROM users u WHERE u.executor_id = e.id AND u.role IN ('expert', 'group_lead') AND u.is_active = 1) AS experts_count,
                       (SELECT COUNT(*) FROM applications a WHERE a.executor_id = e.id) AS applications_count,
                       (SELECT COUNT(*) FROM applications a WHERE a.executor_id = e.id AND a.status = 'completed') AS completed_count
                FROM executors e
                WHERE %s
                ORDER BY e.id ASC
                """.formatted(whereSql),
                params
        ));
        return Map.of("items", rows, "total", rows.size());
    }

    @GetMapping("/executors/{executorId}")
    public Map<String, Object> getExecutor(
            @PathVariable long executorId,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        return db.inTransaction(conn -> {
            Map<String, Object> row = db.queryOne(conn, "SELECT * FROM executors WHERE id = ?", executorId);
            if (row == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Исполнитель (экспертная организация) не найден");
            }
            List<Map<String, Object>> experts = db.queryList(
                    conn,
                    """
                    SELECT id, full_name, iin, position, role, attestation_no,
                           attestation_valid_until, expert_sections, conflict_orgs, email, phone
                    FROM users
                    WHERE executor_id = ? AND is_active = 1
                    ORDER BY role, full_name
                    """,
                    executorId
            );
            List<Map<String, Object>> apps = List.of();
            String role = str(user.get("role"));
            if ("sys_admin".equals(role) || "auditor".equals(role) || "tech_support".equals(role) || Objects.equals(asLong(user.get("executor_id")), executorId)) {
                apps = db.queryList(
                        conn,
                        """
                        SELECT a.id, a.application_number, a.title, a.status, a.contract_amount, a.created_at,
                               c.name AS customer_name
                        FROM applications a
                        JOIN customers c ON c.id = a.customer_id
                        WHERE a.executor_id = ?
                        ORDER BY a.id DESC
                        """,
                        executorId
                );
            }
            return Map.of("executor", row, "experts", experts, "applications", apps);
        });
    }

    @PostMapping("/executors")
    public Map<String, Object> createExecutor(
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin"));

        String name = str(payload.get("name")).trim();
        String bin = str(payload.get("bin")).trim();
        String accredNo = str(payload.get("accreditation_no")).trim();
        String dirName = str(payload.get("director_name")).trim();
        String dirIin = str(payload.get("director_iin")).trim();
        if (name.length() < 2 || !bin.matches("^\\d{12}$") || accredNo.length() < 2 || dirName.length() < 2 || !dirIin.matches("^\\d{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Проверьте наименование, БИН (12 цифр), аккредитацию и ИИН руководителя (12 цифр)");
        }
        String accredValid = str(payload.getOrDefault("accreditation_valid_until", "2029-12-31")).trim();
        if (accredValid.isEmpty()) accredValid = "2029-12-31";
        String region = str(payload.getOrDefault("region", "г. Астана")).trim();
        if (region.isEmpty()) region = "г. Астана";
        final String finalAccredValid = accredValid;
        final String finalRegion = region;

        return db.inTransaction(conn -> {
            if (db.queryOne(conn, "SELECT id FROM executors WHERE bin = ?", bin) != null) {
                throw new ApiException(HttpStatus.CONFLICT, "Экспертная организация с таким БИН уже существует");
            }
            long exId = db.insert(
                    conn,
                    """
                    INSERT INTO executors (
                        name, bin, accreditation_no, accreditation_valid_until,
                        director_name, director_iin, specializations, region,
                        address, phone, email, bank_name, iban, bik, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    name, bin, accredNo, finalAccredValid, dirName, dirIin,
                    str(payload.get("specializations")).trim(),
                    finalRegion,
                    str(payload.get("address")).trim(),
                    str(payload.get("phone")).trim(),
                    str(payload.get("email")).trim(),
                    str(payload.get("bank_name")).trim(),
                    str(payload.get("iban")).trim(),
                    str(payload.get("bik")).trim(),
                    DatabaseService.utcNow()
            );
            db.logAudit(conn, user, "CREATE_EXECUTOR", "executor", exId, "Добавлен исполнитель " + name + " (БИН " + bin + ")");
            return Map.of("executor", db.queryOne(conn, "SELECT * FROM executors WHERE id = ?", exId));
        });
    }

    @PostMapping("/executors/{executorId}/experts")
    public Map<String, Object> addExpertToExecutor(
            @PathVariable long executorId,
            @RequestBody Map<String, Object> payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.requireRoles(user, Set.of("sys_admin", "org_admin"));
        if ("org_admin".equals(str(user.get("role"))) && !Objects.equals(asLong(user.get("executor_id")), executorId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Вы можете управлять сотрудниками только своей экспертной организации");
        }

        String fullName = str(payload.get("full_name")).trim();
        String iin = str(payload.get("iin")).trim();
        String role = str(payload.getOrDefault("role", "expert")).trim();
        if (fullName.length() < 3 || !iin.matches("^\\d{12}$") || !Set.of("expert", "group_lead", "signer", "org_admin").contains(role)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Проверьте ФИО, ИИН (12 цифр) и роль сотрудника");
        }
        String position = str(payload.getOrDefault("position", "Эксперт по разделу")).trim();
        if (position.isEmpty()) position = "Эксперт по разделу";
        String attValid = str(payload.getOrDefault("attestation_valid_until", "2028-12-31")).trim();
        if (attValid.isEmpty()) attValid = "2028-12-31";
        final String finalPos = position;
        final String finalAttValid = attValid;

        return db.inTransaction(conn -> {
            Map<String, Object> ex = db.queryOne(conn, "SELECT * FROM executors WHERE id = ?", executorId);
            if (ex == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Экспертная организация не найдена");
            }
            Path p12Path = db.getKeysDir().resolve("expert_" + iin + "_" + str(ex.get("bin")) + ".p12");
            Map<String, String> cert = ecp.generateDemoP12(p12Path, fullName, iin, "legal", str(ex.get("name")), str(ex.get("bin")), "123456");

            long uid = db.insert(
                    conn,
                    """
                    INSERT INTO users (
                        full_name, iin, entity_type, org_name, org_bin, position, role,
                        executor_id, certificate_serial, certificate_issuer, certificate_valid_to,
                        demo_p12_path, attestation_no, attestation_valid_until, expert_sections,
                        conflict_orgs, email, phone, created_at
                    )
                    VALUES (?, ?, 'legal', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    fullName, iin, str(ex.get("name")), str(ex.get("bin")), finalPos, role, executorId,
                    cert.get("serial"), cert.get("issuer"), cert.get("valid_to"), cert.get("path"),
                    str(payload.get("attestation_no")).trim(),
                    finalAttValid,
                    str(payload.get("expert_sections")).trim(),
                    str(payload.get("conflict_orgs")).trim(),
                    str(payload.get("email")).trim(),
                    str(payload.get("phone")).trim(),
                    DatabaseService.utcNow()
            );
            db.logAudit(conn, user, "ADD_EXPERT", "user", uid, "Добавлен сотрудник " + fullName + " (" + role + ") в " + str(ex.get("name")));
            Map<String, Object> expert = db.queryOne(
                    conn,
                    "SELECT id, full_name, iin, position, role, attestation_no, attestation_valid_until, expert_sections, conflict_orgs FROM users WHERE id = ?",
                    uid
            );
            return Map.of("expert", expert);
        });
    }
}
