package kz.nciskve.service;

import kz.nciskve.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@Service
public class AuthService {

    private static final DateTimeFormatter UTC_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final Map<String, String> ROLE_LABELS_RU = Map.of(
            "sys_admin", "Системный администратор оператора",
            "org_admin", "Администратор экспертной организации",
            "group_lead", "Руководитель экспертной группы",
            "expert", "Эксперт по разделу",
            "signer", "Подписант / руководитель организации",
            "customer", "Заказчик / проектировщик",
            "auditor", "Аудитор / контролёр",
            "tech_support", "Специалист технической поддержки"
    );

    public static final Map<String, String> ROLE_LABELS_KZ = Map.of(
            "sys_admin", "Оператордың жүйелік әкімшісі",
            "org_admin", "Сараптама ұйымының әкімшісі",
            "group_lead", "Сараптама тобының жетекшісі",
            "expert", "Бөлім бойынша сарапшы",
            "signer", "Қол қоюшы / ұйым басшысы",
            "customer", "Тапсырыс беруші / жобалаушы",
            "auditor", "Аудитор / бақылаушы",
            "tech_support", "Техникалық қолдау маманы"
    );

    private final DatabaseService db;

    public AuthService(DatabaseService db) {
        this.db = db;
    }

    public String createSession(Connection conn, long userId, String authMethod, String certSerial, String certSubject) throws SQLException {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        Instant expires = now.plus(7, ChronoUnit.DAYS);
        db.update(
                conn,
                """
                INSERT INTO sessions (token, user_id, auth_method, cert_serial, cert_subject, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                token,
                userId,
                authMethod,
                certSerial != null ? certSerial : "",
                certSubject != null ? certSubject : "",
                UTC_FMT.format(now),
                UTC_FMT.format(expires)
        );
        return token;
    }

    public Map<String, Object> getCurrentUser(String authHeader, String queryToken) {
        String rawToken = queryToken;
        if (authHeader != null && authHeader.toLowerCase().startsWith("bearer ")) {
            rawToken = authHeader.substring(7).trim();
        }
        if (rawToken == null || rawToken.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Требуется авторизация с помощью ЭЦП");
        }
        final String tok = rawToken;
        Map<String, Object> user = db.inTransaction(conn -> db.queryOne(
                conn,
                """
                SELECT u.*, s.auth_method, s.cert_serial AS session_cert_serial, s.expires_at,
                       e.name AS executor_name, e.bin AS executor_bin,
                       c.name AS customer_name, c.iin_bin AS customer_iin_bin
                FROM sessions s
                JOIN users u ON u.id = s.user_id
                LEFT JOIN executors e ON e.id = u.executor_id
                LEFT JOIN customers c ON c.id = u.customer_id
                WHERE s.token = ? AND u.is_active = 1
                """,
                tok
        ));
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Сессия недействительна или истекла");
        }
        if (str(user.get("expires_at")).compareTo(DatabaseService.utcNow()) < 0) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Срок действия сессии истёк");
        }
        user.remove("demo_p12_password");
        return user;
    }

    public void enrichRoleLabels(Map<String, Object> user) {
        String role = str(user.get("role"));
        user.put("role_label_ru", ROLE_LABELS_RU.getOrDefault(role, role));
        user.put("role_label_kz", ROLE_LABELS_KZ.getOrDefault(role, role));
    }

    public void requireRoles(Map<String, Object> user, Set<String> allowed) {
        String role = str(user.get("role"));
        if (!allowed.contains(role)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "Недостаточно прав для роли '" + ROLE_LABELS_RU.getOrDefault(role, role) + "'"
            );
        }
    }

    public void checkApplicationAccess(Map<String, Object> user, Map<String, Object> appRow) {
        String role = str(user.get("role"));
        if ("sys_admin".equals(role) || "auditor".equals(role) || "tech_support".equals(role)) {
            return;
        }
        if ("customer".equals(role)) {
            if (!Objects.equals(asLong(appRow.get("customer_id")), asLong(user.get("customer_id")))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Доступ запрещён: заявка принадлежит другому заказчику");
            }
            return;
        }
        if (!Objects.equals(asLong(appRow.get("executor_id")), asLong(user.get("executor_id")))) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "Изоляция данных: экспертное дело принадлежит другой экспертной организации"
            );
        }
    }

    public record TenantFilter(String sql, List<Object> params) {
    }

    public TenantFilter buildTenantFilter(Map<String, Object> user, String tableAlias) {
        String role = str(user.get("role"));
        String prefix = (tableAlias != null && !tableAlias.isEmpty()) ? tableAlias + "." : "";
        if ("sys_admin".equals(role) || "auditor".equals(role) || "tech_support".equals(role)) {
            return new TenantFilter("1=1", new ArrayList<>());
        }
        if ("customer".equals(role)) {
            Long cid = asLong(user.get("customer_id"));
            List<Object> p = new ArrayList<>();
            p.add(cid != null ? cid : -1L);
            return new TenantFilter(prefix + "customer_id = ?", p);
        }
        Long eid = asLong(user.get("executor_id"));
        List<Object> p = new ArrayList<>();
        p.add(eid != null ? eid : -1L);
        return new TenantFilter(prefix + "executor_id = ?", p);
    }
}
