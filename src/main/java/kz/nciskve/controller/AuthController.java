package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final DatabaseService db;
    private final AuthService auth;
    private final EcpService ecp;

    public AuthController(DatabaseService db, AuthService auth, EcpService ecp) {
        this.db = db;
        this.auth = auth;
        this.ecp = ecp;
    }

    @GetMapping("/demo-keys")
    public Map<String, Object> listDemoKeys() {
        List<Map<String, Object>> rows = db.inTransaction(conn -> db.queryList(
                conn,
                """
                SELECT u.id, u.full_name, u.iin, u.entity_type, u.org_name, u.org_bin,
                       u.position, u.role, u.certificate_serial, u.certificate_issuer,
                       u.certificate_valid_to, u.demo_p12_path, u.executor_id, u.customer_id,
                       e.name AS executor_name, c.name AS customer_name
                FROM users u
                LEFT JOIN executors e ON e.id = u.executor_id
                LEFT JOIN customers c ON c.id = u.customer_id
                WHERE u.is_active = 1
                ORDER BY
                    CASE u.role
                        WHEN 'customer' THEN 1
                        WHEN 'signer' THEN 2
                        WHEN 'group_lead' THEN 3
                        WHEN 'expert' THEN 4
                        WHEN 'org_admin' THEN 5
                        WHEN 'tech_support' THEN 6
                        WHEN 'sys_admin' THEN 7
                        WHEN 'auditor' THEN 8
                        ELSE 9
                    END, u.id
                """
        ));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : rows) {
            auth.enrichRoleLabels(item);
            String p12Path = str(item.get("demo_p12_path"));
            item.put("has_p12", !p12Path.isEmpty() && Files.exists(Path.of(p12Path)));
            item.remove("demo_p12_path");
            result.add(item);
        }
        return Map.of("keys", result);
    }

    @GetMapping("/demo-keys/{userId}/download")
    public ResponseEntity<Resource> downloadDemoP12(@PathVariable long userId) {
        Map<String, Object> row = db.inTransaction(conn ->
                db.queryOne(conn, "SELECT full_name, iin, demo_p12_path FROM users WHERE id = ?", userId));
        if (row == null || str(row.get("demo_p12_path")).isEmpty() || !Files.exists(Path.of(str(row.get("demo_p12_path"))))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Файл тестового ключа ЭЦП не найден");
        }
        String filename = "AUTH_RSA256_" + str(row.get("iin")) + ".p12";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok()
                .headers(headers)
                .contentType(MediaType.parseMediaType("application/x-pkcs12"))
                .body(new FileSystemResource(Path.of(str(row.get("demo_p12_path")))));
    }

    @PostMapping("/login-demo")
    public Map<String, Object> loginDemo(@RequestBody Map<String, Object> payload) {
        Long userId = asLong(payload.get("user_id"));
        if (userId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите user_id");
        }
        String password = payload.containsKey("password") ? str(payload.get("password")) : "123456";

        return db.inTransaction(conn -> {
            Map<String, Object> user = db.queryOne(conn, "SELECT * FROM users WHERE id = ? AND is_active = 1", userId);
            if (user == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Пользователь ЭЦП не найден");
            }
            String p12PathStr = str(user.get("demo_p12_path"));
            Path p12Path = !p12PathStr.isEmpty() ? Path.of(p12PathStr) : null;
            String certSerial = str(user.get("certificate_serial"));
            String certSubject = "CN=" + str(user.get("full_name")) + ", SERIALNUMBER=IIN" + str(user.get("iin"));

            if (p12Path != null && Files.exists(p12Path)) {
                try {
                    EcpService.ParsedCertificate parsed = ecp.parseP12Certificate(Files.readAllBytes(p12Path), password);
                    certSerial = parsed.certSerial();
                    certSubject = parsed.subjectRfc4514();
                } catch (IllegalArgumentException ex) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, ex.getMessage());
                }
            } else if (!password.equals(str(user.get("demo_p12_password")))) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "Неверный пароль ключа ЭЦП");
            }

            String token = auth.createSession(conn, userId, "ecp_demo", certSerial, certSubject);
            db.logAudit(
                    conn, user, "LOGIN_ECP", "user", userId,
                    "Вход по ЭЦП (" + ("legal".equals(str(user.get("entity_type"))) ? "ЮЛ" : "ФЛ") + "), сертификат № " + certSerial
            );

            user.remove("demo_p12_password");
            auth.enrichRoleLabels(user);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("token", token);
            resp.put("user", user);
            return resp;
        });
    }

    @PostMapping("/inspect-p12")
    public Map<String, Object> inspectP12(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "password", defaultValue = "") String password
    ) throws IOException {
        byte[] raw = file.getBytes();
        if (raw.length == 0 || raw.length > 2 * 1024 * 1024) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Загрузите корректный файл .p12 / .pfx (до 2 МБ)");
        }
        try {
            return ecp.parseP12Certificate(raw, password).toPublicInfoMap();
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, ex.getMessage());
        }
    }

    /** Список исполнителей из файла executor_iins.json в корне проекта: {"iins": [...], "bins": [...]} */
    private boolean isListedExecutor(String iin, String bin) {
        try {
            Path p = Path.of("executor_iins.json");
            if (!Files.exists(p)) return false;
            com.fasterxml.jackson.databind.JsonNode root =
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(p, StandardCharsets.UTF_8));
            for (String key : new String[]{"iins", "bins"}) {
                String val = "iins".equals(key) ? iin : bin;
                if (val == null || val.isBlank() || !root.has(key)) continue;
                for (com.fasterxml.jackson.databind.JsonNode n : root.get(key)) {
                    if (val.equals(n.asText().trim())) return true;
                }
            }
        } catch (Exception ex) {
            System.err.println("[AUTH] Не удалось прочитать executor_iins.json: " + ex.getMessage());
        }
        return false;
    }

    @PostMapping("/login-p12")
    public Map<String, Object> loginWithP12(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "password", defaultValue = "") String password,
            @RequestParam(value = "entity_type_hint", required = false) String entityTypeHint,
            @RequestParam(value = "account_kind", defaultValue = "") String accountKind
    ) throws IOException {
        byte[] raw = file.getBytes();
        if (raw.length == 0 || raw.length > 2 * 1024 * 1024) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Загрузите корректный файл сертификата .p12 / .pfx (до 2 МБ)");
        }

        EcpService.ParsedCertificate parsed;
        try {
            parsed = ecp.parseP12Certificate(raw, password);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, ex.getMessage());
        }

        String entityType = parsed.entityType();
        if (("individual".equals(entityTypeHint) || "legal".equals(entityTypeHint)) && parsed.orgBin().isEmpty()) {
            entityType = entityTypeHint;
        }
        final String finalEntityType = entityType;
        String iin = parsed.iin();
        String orgBin = parsed.orgBin();
        String fullName = !parsed.fullName().isEmpty() ? parsed.fullName() : "Владелец ЭЦП";
        String orgName = parsed.orgName();

        return db.inTransaction(conn -> {
            Map<String, Object> row;
            if (!orgBin.isEmpty()) {
                row = db.queryOne(conn, "SELECT * FROM users WHERE iin = ? AND org_bin = ? AND is_active = 1", iin, orgBin);
            } else {
                row = db.queryOne(conn, "SELECT * FROM users WHERE iin = ? AND (org_bin = '' OR org_bin IS NULL) AND is_active = 1", iin);
            }
            if (row == null && !iin.isEmpty()) {
                row = db.queryOne(conn, "SELECT * FROM users WHERE iin = ? AND is_active = 1 LIMIT 1", iin);
            }

            // Роль определяется автоматически: если БИН организации из сертификата есть в реестре исполнителей — это исполнитель
            Long execId = null;
            {
                Map<String, Object> exRow = null;
                if (!orgBin.isEmpty()) {
                    exRow = db.queryOne(conn, "SELECT id FROM executors WHERE bin = ? AND status = 'active'", orgBin);
                }
                if (exRow == null && !iin.isEmpty()) {
                    exRow = db.queryOne(conn, "SELECT id FROM executors WHERE director_iin = ? AND status = 'active'", iin);
                }
                if (exRow != null) execId = asLong(exRow.get("id"));
            }
            if (execId == null && ((row == null && "executor".equals(accountKind)) || isListedExecutor(iin, orgBin))) {
                // Первый вход с явным подтверждением роли «Исполнитель» — заводим запись организации в реестре
                String exBin = !orgBin.isEmpty() ? orgBin : iin;
                execId = db.insert(
                        conn,
                        """
                        INSERT INTO executors (
                            name, bin, accreditation_no, accreditation_valid_until,
                            director_name, director_iin, specializations, region, created_at
                        )
                        VALUES (?, ?, ?, '2029-12-31', ?, ?, 'Общестроительная экспертиза, Инженерные сети', 'г. Астана', ?)
                        """,
                        orgName.isEmpty() ? fullName : orgName, exBin,
                        "АКК-РК-" + exBin.substring(Math.max(0, exBin.length() - 4)),
                        fullName, iin, DatabaseService.utcNow()
                );
            }
            if (row == null && execId == null && !"customer".equals(accountKind)) {
                throw new ApiException(HttpStatus.CONFLICT, "NEED_ROLE");
            }
            boolean wantExecutor = execId != null;
            if (wantExecutor) {
                // Пользователь был ранее автоматически создан как заказчик — переводим в исполнителя
                if (row != null && "customer".equals(String.valueOf(row.get("role")))) {
                    db.update(conn, "UPDATE users SET role = 'signer', executor_id = ?, customer_id = NULL WHERE id = ?", execId, row.get("id"));
                    row.put("role", "signer");
                    row.put("executor_id", execId);
                    row.put("customer_id", null);
                }
            }

            Map<String, Object> user;
            if (row != null) {
                user = row;
                db.update(
                        conn,
                        "UPDATE users SET certificate_serial = ?, certificate_issuer = ?, certificate_valid_to = ? WHERE id = ?",
                        parsed.certSerial(), parsed.certIssuer(), parsed.validTo(), user.get("id")
                );
                user.put("certificate_serial", parsed.certSerial());
                user.put("certificate_issuer", parsed.certIssuer());
                user.put("certificate_valid_to", parsed.validTo());
            } else {
                String now = DatabaseService.utcNow();
                if (wantExecutor) {
                    long newUid = db.insert(
                            conn,
                            """
                            INSERT INTO users (
                                full_name, iin, entity_type, org_name, org_bin, position, role,
                                executor_id, certificate_serial, certificate_issuer, certificate_valid_to, created_at
                            )
                            VALUES (?, ?, 'legal', ?, ?, 'Руководитель', 'signer', ?, ?, ?, ?, ?)
                            """,
                            fullName, iin, orgName, orgBin, execId,
                            parsed.certSerial(), parsed.certIssuer(), parsed.validTo(), now
                    );
                    user = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", newUid);
                } else {
                String custKey = ("legal".equals(finalEntityType) && !orgBin.isEmpty())
                        ? orgBin
                        : (!iin.isEmpty() ? iin : parsed.certSerial().substring(0, Math.min(12, parsed.certSerial().length())));
                String custName = ("legal".equals(finalEntityType) && !orgName.isEmpty()) ? orgName : fullName;

                Map<String, Object> custRow = db.queryOne(conn, "SELECT id FROM customers WHERE iin_bin = ?", custKey);
                long customerId;
                if (custRow != null) {
                    customerId = asLong(custRow.get("id"));
                } else {
                    customerId = db.insert(
                            conn,
                            """
                            INSERT INTO customers (entity_type, name, iin_bin, director_name, director_iin, region, created_at)
                            VALUES (?, ?, ?, ?, ?, 'г. Астана', ?)
                            """,
                            finalEntityType, custName, custKey, "legal".equals(finalEntityType) ? fullName : "", iin, now
                    );
                }

                long uid = db.insert(
                        conn,
                        """
                        INSERT INTO users (
                            full_name, iin, entity_type, org_name, org_bin, position, role,
                            customer_id, certificate_serial, certificate_issuer, certificate_valid_to, created_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, 'customer', ?, ?, ?, ?, ?)
                        """,
                        fullName,
                        !iin.isEmpty() ? iin : custKey,
                        finalEntityType,
                        orgName,
                        orgBin,
                        "legal".equals(finalEntityType) ? "Руководитель" : "Физическое лицо",
                        customerId,
                        parsed.certSerial(),
                        parsed.certIssuer(),
                        parsed.validTo(),
                        now
                );
                user = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", uid);
                }
            }

            long uid = asLong(user.get("id"));
            String token = auth.createSession(conn, uid, "ecp_p12", parsed.certSerial(), parsed.subjectRfc4514());
            db.logAudit(
                    conn, user, "LOGIN_ECP_P12", "user", uid,
                    "Вход с загруженным файлом ЭЦП (.p12), тип=" + ("legal".equals(finalEntityType) ? "ЮЛ" : "ФЛ") + ", серийный № " + parsed.certSerial()
            );

            user.remove("demo_p12_password");
            auth.enrichRoleLabels(user);

            Map<String, Object> certMap = new LinkedHashMap<>();
            certMap.put("serial", parsed.certSerial());
            certMap.put("issuer", parsed.certIssuer());
            certMap.put("valid_to", parsed.validTo());
            certMap.put("entity_type", finalEntityType);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("token", token);
            resp.put("user", user);
            resp.put("certificate", certMap);
            return resp;
        });
    }

    @PostMapping("/register-ecp")
    public Map<String, Object> registerEcp(@RequestBody Map<String, Object> payload) {
        String entityType = str(payload.get("entity_type"));
        if (!"individual".equals(entityType) && !"legal".equals(entityType)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите entity_type: individual или legal");
        }
        String accountKind = str(payload.getOrDefault("account_kind", "customer"));
        if (!"customer".equals(accountKind) && !"executor".equals(accountKind)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите account_kind: customer или executor");
        }
        String fullName = str(payload.get("full_name")).trim();
        String iin = str(payload.get("iin")).trim();
        if (fullName.length() < 3 || !iin.matches("^\\d{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Укажите корректные ФИО и ИИН (12 цифр)");
        }
        String orgName = str(payload.get("org_name")).trim();
        String orgBin = str(payload.get("org_bin")).trim();
        String position = str(payload.get("position")).trim();
        String region = str(payload.getOrDefault("region", "г. Астана")).trim();
        if (region.isEmpty()) region = "г. Астана";
        String phone = str(payload.get("phone")).trim();
        String email = str(payload.get("email")).trim();
        String password = str(payload.getOrDefault("password", "123456"));
        if (password.length() < 4) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Пароль ключа должен содержать минимум 4 символа");
        }

        if ("legal".equals(entityType)) {
            if (orgName.isEmpty() || !orgBin.matches("^\\d{12}$")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Для юридического лица укажите наименование организации и БИН (12 цифр)");
            }
        }
        if ("executor".equals(accountKind) && !"legal".equals(entityType)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Исполнителем (экспертной организацией) может быть только юридическое лицо");
        }

        final String finalRegion = region;
        return db.inTransaction(conn -> {
            Map<String, Object> existing = db.queryOne(conn, "SELECT id FROM users WHERE iin = ? AND org_bin = ?", iin, orgBin);
            if (existing != null) {
                throw new ApiException(HttpStatus.CONFLICT, "Пользователь с таким ИИН/БИН уже зарегистрирован в системе");
            }

            String now = DatabaseService.utcNow();
            Long customerId = null;
            Long executorId = null;
            String role = "customer";

            if ("executor".equals(accountKind)) {
                role = "signer";
                Map<String, Object> exRow = db.queryOne(conn, "SELECT id FROM executors WHERE bin = ?", orgBin);
                if (exRow != null) {
                    executorId = asLong(exRow.get("id"));
                } else {
                    executorId = db.insert(
                            conn,
                            """
                            INSERT INTO executors (
                                name, bin, accreditation_no, accreditation_valid_until,
                                director_name, director_iin, specializations, region, phone, email, created_at
                            )
                            VALUES (?, ?, ?, '2029-12-31', ?, ?, 'Общестроительная экспертиза, Инженерные сети', ?, ?, ?, ?)
                            """,
                            orgName, orgBin, "АКК-РК-" + orgBin.substring(orgBin.length() - 4),
                            fullName, iin, finalRegion, phone, email, now
                    );
                }
            } else {
                String custKey = "legal".equals(entityType) ? orgBin : iin;
                String custName = "legal".equals(entityType) ? orgName : fullName;
                Map<String, Object> cRow = db.queryOne(conn, "SELECT id FROM customers WHERE iin_bin = ?", custKey);
                if (cRow != null) {
                    customerId = asLong(cRow.get("id"));
                } else {
                    customerId = db.insert(
                            conn,
                            """
                            INSERT INTO customers (
                                entity_type, name, iin_bin, director_name, director_iin,
                                region, phone, email, created_at
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            entityType, custName, custKey,
                            "legal".equals(entityType) ? fullName : "",
                            "legal".equals(entityType) ? iin : "",
                            finalRegion, phone, email, now
                    );
                }
            }

            Path p12Path = db.getKeysDir().resolve("user_" + iin + "_" + (!orgBin.isEmpty() ? orgBin : "fl") + ".p12");
            Map<String, String> certInfo = ecp.generateDemoP12(p12Path, fullName, iin, entityType, orgName, orgBin, password);

            long uid = db.insert(
                    conn,
                    """
                    INSERT INTO users (
                        full_name, iin, entity_type, org_name, org_bin, position, role,
                        executor_id, customer_id, certificate_serial, certificate_issuer,
                        certificate_valid_to, demo_p12_path, demo_p12_password, email, phone, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    fullName, iin, entityType, orgName, orgBin,
                    !position.isEmpty() ? position : ("legal".equals(entityType) ? "Руководитель" : "Физическое лицо"),
                    role, executorId, customerId,
                    certInfo.get("serial"), certInfo.get("issuer"), certInfo.get("valid_to"),
                    certInfo.get("path"), password, email, phone, now
            );

            Map<String, Object> user = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", uid);
            String token = auth.createSession(conn, uid, "ecp_p12", certInfo.get("serial"), "CN=" + fullName);
            db.logAudit(
                    conn, user, "REGISTER_ECP", "user", uid,
                    "Регистрация нового профиля (" + entityType + ", " + accountKind + ") и выпуск ЭЦП № " + certInfo.get("serial")
            );

            user.remove("demo_p12_password");
            auth.enrichRoleLabels(user);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("token", token);
            resp.put("user", user);
            resp.put("p12_download_url", "/api/auth/demo-keys/" + uid + "/download");
            return resp;
        });
    }

    @GetMapping("/me")
    public Map<String, Object> getMe(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        auth.enrichRoleLabels(user);
        return Map.of("user", user);
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        long uid = asLong(user.get("id"));
        db.inTransactionVoid(conn -> {
            db.update(conn, "DELETE FROM sessions WHERE user_id = ?", uid);
            db.logAudit(conn, user, "LOGOUT", "user", uid, "Выход из системы");
        });
        return Map.of("ok", true);
    }
}
