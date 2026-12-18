package kz.nciskve.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DatabaseService {

    private static final DateTimeFormatter UTC_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);

    private final Path baseDir;
    private final Path storageDir;
    private final Path uploadsDir;
    private final Path generatedDir;
    private final Path keysDir;
    private final Path dbPath;

    public DatabaseService(@Value("${ncis.db-path:}") String configuredDbPath) {
        this.baseDir = Path.of("").toAbsolutePath().normalize();
        this.storageDir = baseDir.resolve("storage");
        this.uploadsDir = storageDir.resolve("uploads");
        this.generatedDir = storageDir.resolve("generated");
        this.keysDir = storageDir.resolve("demo_keys");

        String envDb = System.getenv("NCIS_DB_PATH");
        if (configuredDbPath != null && !configuredDbPath.isBlank()) {
            this.dbPath = Path.of(configuredDbPath).toAbsolutePath().normalize();
        } else if (envDb != null && !envDb.isBlank()) {
            this.dbPath = Path.of(envDb).toAbsolutePath().normalize();
        } else {
            this.dbPath = storageDir.resolve("ncis_kve.db");
        }
        ensureStorageDirs();
    }

    public Path getBaseDir() {
        return baseDir;
    }

    public Path getStorageDir() {
        return storageDir;
    }

    public Path getUploadsDir() {
        return uploadsDir;
    }

    public Path getGeneratedDir() {
        return generatedDir;
    }

    public Path getKeysDir() {
        return keysDir;
    }

    public Path getDbPath() {
        return dbPath;
    }

    public void ensureStorageDirs() {
        try {
            Files.createDirectories(storageDir);
            Files.createDirectories(uploadsDir);
            Files.createDirectories(generatedDir);
            Files.createDirectories(keysDir);
            if (dbPath.getParent() != null) {
                Files.createDirectories(dbPath.getParent());
            }
        } catch (IOException e) {
            throw new RuntimeException("Не удалось создать каталоги хранилища", e);
        }
    }

    public static String utcNow() {
        return UTC_FMT.format(Instant.now());
    }

    public Connection getConnection() throws SQLException {
        ensureStorageDirs();
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON;");
            st.execute("PRAGMA journal_mode = WAL;");
            st.execute("PRAGMA busy_timeout = 5000;");
        }
        return conn;
    }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection conn) throws Exception;
    }

    @FunctionalInterface
    public interface SqlConsumer {
        void accept(Connection conn) throws Exception;
    }

    public <T> T inTransaction(SqlFunction<T> work) {
        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                T result = work.apply(conn);
                conn.commit();
                return result;
            } catch (RuntimeException ex) {
                rollbackQuietly(conn);
                throw ex;
            } catch (Exception ex) {
                rollbackQuietly(conn);
                throw new RuntimeException(ex.getMessage(), ex);
            }
        } catch (SQLException ex) {
            throw new RuntimeException("Ошибка базы данных: " + ex.getMessage(), ex);
        }
    }

    public void inTransactionVoid(SqlConsumer work) {
        inTransaction(conn -> {
            work.accept(conn);
            return null;
        });
    }

    private void rollbackQuietly(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
        }
    }

    public void initDb() {
        migrateUsersRoleConstraintIfNeeded();
        inTransactionVoid(conn -> {
            for (String stmt : SCHEMA_STATEMENTS) {
                try (Statement st = conn.createStatement()) {
                    st.execute(stmt);
                }
            }
            List<Map<String, Object>> cols = queryList(conn, "PRAGMA table_info(document_signatures)");
            boolean hasCertPem = cols.stream().anyMatch(c -> "cert_pem".equals(c.get("name")));
            if (!hasCertPem) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ALTER TABLE document_signatures ADD COLUMN cert_pem TEXT NOT NULL DEFAULT ''");
                }
            }
        });
    }

    private void migrateUsersRoleConstraintIfNeeded() {
        ensureStorageDirs();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            Map<String, Object> tableDef = queryOne(
                    conn,
                    "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'users'"
            );
            if (tableDef == null) {
                return;
            }
            String sql = str(tableDef.get("sql"));
            if (sql.contains("tech_support")) {
                return;
            }
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000;");
                st.execute("PRAGMA foreign_keys = OFF;");
            }
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("""
                        CREATE TABLE users_migrated (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            full_name TEXT NOT NULL,
                            iin TEXT NOT NULL,
                            entity_type TEXT NOT NULL CHECK(entity_type IN ('individual', 'legal')),
                            org_name TEXT DEFAULT '',
                            org_bin TEXT DEFAULT '',
                            position TEXT DEFAULT '',
                            role TEXT NOT NULL CHECK(role IN (
                                'sys_admin', 'org_admin', 'group_lead', 'expert', 'signer', 'customer', 'auditor', 'tech_support'
                            )),
                            executor_id INTEGER REFERENCES executors(id) ON DELETE SET NULL,
                            customer_id INTEGER REFERENCES customers(id) ON DELETE SET NULL,
                            certificate_serial TEXT DEFAULT '',
                            certificate_issuer TEXT DEFAULT 'НУЦ РК (RSA/GOST Test CA)',
                            certificate_valid_to TEXT DEFAULT '2027-12-31',
                            demo_p12_path TEXT DEFAULT '',
                            demo_p12_password TEXT DEFAULT '123456',
                            attestation_no TEXT DEFAULT '',
                            attestation_valid_until TEXT DEFAULT '',
                            expert_sections TEXT DEFAULT '',
                            conflict_orgs TEXT DEFAULT '',
                            email TEXT DEFAULT '',
                            phone TEXT DEFAULT '',
                            is_active INTEGER NOT NULL DEFAULT 1,
                            created_at TEXT NOT NULL
                        )
                        """);
                st.execute("""
                        INSERT INTO users_migrated (
                            id, full_name, iin, entity_type, org_name, org_bin, position, role,
                            executor_id, customer_id, certificate_serial, certificate_issuer,
                            certificate_valid_to, demo_p12_path, demo_p12_password,
                            attestation_no, attestation_valid_until, expert_sections, conflict_orgs,
                            email, phone, is_active, created_at
                        )
                        SELECT
                            id, full_name, iin, entity_type, org_name, org_bin, position, role,
                            executor_id, customer_id, certificate_serial, certificate_issuer,
                            certificate_valid_to, demo_p12_path, demo_p12_password,
                            attestation_no, attestation_valid_until, expert_sections, conflict_orgs,
                            email, phone, is_active, created_at
                        FROM users
                        """);
                st.execute("DROP TABLE users");
                st.execute("ALTER TABLE users_migrated RENAME TO users");
                conn.commit();
            } catch (Exception ex) {
                rollbackQuietly(conn);
                throw ex;
            } finally {
                conn.setAutoCommit(true);
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA foreign_keys = ON;");
                }
            }
        } catch (SQLException ex) {
            throw new RuntimeException("Ошибка миграции таблицы users: " + ex.getMessage(), ex);
        }
    }

    public List<Map<String, Object>> queryList(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return readRows(rs);
            }
        }
    }

    public List<Map<String, Object>> queryListParams(Connection conn, String sql, List<Object> params) throws SQLException {
        return queryList(conn, sql, params.toArray());
    }

    public Map<String, Object> queryOne(Connection conn, String sql, Object... params) throws SQLException {
        List<Map<String, Object>> list = queryList(conn, sql, params);
        return list.isEmpty() ? null : list.get(0);
    }

    public Map<String, Object> queryOneParams(Connection conn, String sql, List<Object> params) throws SQLException {
        return queryOne(conn, sql, params.toArray());
    }

    public long queryLong(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    public long queryLongParams(Connection conn, String sql, List<Object> params) throws SQLException {
        return queryLong(conn, sql, params.toArray());
    }

    public double queryDoubleParams(Connection conn, String sql, List<Object> params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params.toArray());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDouble(1) : 0.0;
            }
        }
    }

    public int update(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            return ps.executeUpdate();
        }
    }

    public long insert(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindParams(ps, params);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT last_insert_rowid()")) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private void bindParams(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    private List<Map<String, Object>> readRows(ResultSet rs) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= colCount; i++) {
                String label = meta.getColumnLabel(i);
                row.put(label, rs.getObject(i));
            }
            rows.add(row);
        }
        return rows;
    }

    public int nextSequence(Connection conn, String seqKey) throws SQLException {
        Map<String, Object> row = queryOne(conn, "SELECT last_value FROM sequences WHERE seq_key = ?", seqKey);
        if (row == null) {
            update(conn, "INSERT INTO sequences (seq_key, last_value) VALUES (?, 1)", seqKey);
            return 1;
        }
        int nextVal = ((Number) row.get("last_value")).intValue() + 1;
        update(conn, "UPDATE sequences SET last_value = ? WHERE seq_key = ?", nextVal, seqKey);
        return nextVal;
    }

    public void logAudit(Connection conn, Map<String, Object> user, String action, String entityType, Object entityId, String details) throws SQLException {
        update(
                conn,
                """
                INSERT INTO audit_logs (user_id, actor_name, actor_role, actor_iin, executor_id, action, entity_type, entity_id, details, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                user != null ? user.get("id") : null,
                user != null ? str(user.get("full_name")) : "Система",
                user != null ? str(user.get("role")) : "system",
                user != null ? str(user.get("iin")) : "",
                user != null ? user.get("executor_id") : null,
                action,
                entityType,
                String.valueOf(entityId),
                details != null ? details : "",
                utcNow()
        );
    }

    public static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public static Long asLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : Long.parseLong(s);
    }

    public static int asInt(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? 0 : Integer.parseInt(s);
    }

    public static double asDouble(Object o) {
        if (o == null) return 0.0;
        if (o instanceof Number n) return n.doubleValue();
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? 0.0 : Double.parseDouble(s);
    }

    private static final String[] SCHEMA_STATEMENTS = new String[]{
            """
            CREATE TABLE IF NOT EXISTS executors (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                bin TEXT NOT NULL UNIQUE,
                accreditation_no TEXT NOT NULL,
                accreditation_valid_until TEXT NOT NULL,
                director_name TEXT NOT NULL,
                director_iin TEXT NOT NULL,
                specializations TEXT NOT NULL DEFAULT '',
                region TEXT NOT NULL DEFAULT 'г. Астана',
                address TEXT NOT NULL DEFAULT '',
                phone TEXT NOT NULL DEFAULT '',
                email TEXT NOT NULL DEFAULT '',
                bank_name TEXT NOT NULL DEFAULT '',
                iban TEXT NOT NULL DEFAULT '',
                bik TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'active',
                rating REAL NOT NULL DEFAULT 5.0,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS customers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                entity_type TEXT NOT NULL CHECK(entity_type IN ('individual', 'legal')),
                name TEXT NOT NULL,
                iin_bin TEXT NOT NULL UNIQUE,
                director_name TEXT DEFAULT '',
                director_iin TEXT DEFAULT '',
                region TEXT NOT NULL DEFAULT 'г. Астана',
                address TEXT NOT NULL DEFAULT '',
                phone TEXT NOT NULL DEFAULT '',
                email TEXT NOT NULL DEFAULT '',
                bank_name TEXT NOT NULL DEFAULT '',
                iban TEXT NOT NULL DEFAULT '',
                bik TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'active',
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                full_name TEXT NOT NULL,
                iin TEXT NOT NULL,
                entity_type TEXT NOT NULL CHECK(entity_type IN ('individual', 'legal')),
                org_name TEXT DEFAULT '',
                org_bin TEXT DEFAULT '',
                position TEXT DEFAULT '',
                role TEXT NOT NULL CHECK(role IN (
                    'sys_admin', 'org_admin', 'group_lead', 'expert', 'signer', 'customer', 'auditor', 'tech_support'
                )),
                executor_id INTEGER REFERENCES executors(id) ON DELETE SET NULL,
                customer_id INTEGER REFERENCES customers(id) ON DELETE SET NULL,
                certificate_serial TEXT DEFAULT '',
                certificate_issuer TEXT DEFAULT 'НУЦ РК (RSA/GOST Test CA)',
                certificate_valid_to TEXT DEFAULT '2027-12-31',
                demo_p12_path TEXT DEFAULT '',
                demo_p12_password TEXT DEFAULT '123456',
                attestation_no TEXT DEFAULT '',
                attestation_valid_until TEXT DEFAULT '',
                expert_sections TEXT DEFAULT '',
                conflict_orgs TEXT DEFAULT '',
                email TEXT DEFAULT '',
                phone TEXT DEFAULT '',
                is_active INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                auth_method TEXT NOT NULL,
                cert_serial TEXT DEFAULT '',
                cert_subject TEXT DEFAULT '',
                created_at TEXT NOT NULL,
                expires_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS document_types (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                code TEXT NOT NULL UNIQUE,
                name_ru TEXT NOT NULL,
                name_kz TEXT NOT NULL,
                stage TEXT NOT NULL DEFAULT 'application',
                is_required INTEGER NOT NULL DEFAULT 1,
                allowed_formats TEXT NOT NULL DEFAULT 'pdf,docx,xlsx,dwg,zip,jpg,png',
                max_size_mb INTEGER NOT NULL DEFAULT 50,
                description TEXT DEFAULT '',
                sort_order INTEGER NOT NULL DEFAULT 10,
                is_active INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS sequences (
                seq_key TEXT PRIMARY KEY,
                last_value INTEGER NOT NULL DEFAULT 0
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS applications (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_number TEXT NOT NULL UNIQUE,
                system_uuid TEXT NOT NULL UNIQUE,
                portal_project_id TEXT DEFAULT '',
                title TEXT NOT NULL,
                object_address TEXT NOT NULL,
                region TEXT NOT NULL DEFAULT 'г. Астана',
                designer_name TEXT NOT NULL DEFAULT '',
                designer_bin TEXT NOT NULL DEFAULT '',
                project_stage TEXT NOT NULL DEFAULT 'Рабочий проект (РП)',
                expertise_type TEXT NOT NULL DEFAULT 'Комплексная вневедомственная экспертиза',
                estimated_cost REAL NOT NULL DEFAULT 0,
                contract_amount REAL NOT NULL DEFAULT 0,
                deadline_days INTEGER NOT NULL DEFAULT 30,
                description TEXT DEFAULT '',
                customer_id INTEGER NOT NULL REFERENCES customers(id),
                executor_id INTEGER NOT NULL REFERENCES executors(id),
                group_lead_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
                status TEXT NOT NULL DEFAULT 'application',
                completeness_status TEXT NOT NULL DEFAULT 'pending',
                completeness_comment TEXT DEFAULT '',
                created_by INTEGER REFERENCES users(id),
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS expert_assignments (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                expert_id INTEGER NOT NULL REFERENCES users(id),
                section_code TEXT NOT NULL,
                section_name TEXT NOT NULL,
                basis TEXT NOT NULL DEFAULT 'Приказ руководителя экспертной группы',
                due_date TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'assigned',
                conflict_checked INTEGER NOT NULL DEFAULT 1,
                attestation_checked INTEGER NOT NULL DEFAULT 1,
                assigned_by INTEGER REFERENCES users(id),
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS application_documents (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                doc_type_id INTEGER REFERENCES document_types(id) ON DELETE SET NULL,
                doc_type_name TEXT NOT NULL,
                original_filename TEXT NOT NULL,
                stored_path TEXT NOT NULL,
                file_format TEXT NOT NULL,
                file_size INTEGER NOT NULL,
                sha256_hash TEXT NOT NULL,
                version INTEGER NOT NULL DEFAULT 1,
                classification TEXT NOT NULL DEFAULT 'confidential',
                uploaded_by INTEGER REFERENCES users(id),
                uploaded_by_name TEXT NOT NULL,
                notes TEXT DEFAULT '',
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS remarks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                section_name TEXT NOT NULL,
                document_id INTEGER REFERENCES application_documents(id) ON DELETE SET NULL,
                document_version INTEGER DEFAULT 1,
                sheet_node TEXT DEFAULT '',
                category TEXT NOT NULL DEFAULT 'Нормативное несоответствие',
                normative_basis TEXT NOT NULL DEFAULT '',
                summary TEXT NOT NULL,
                due_date TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'sent',
                author_id INTEGER REFERENCES users(id),
                author_name TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS remark_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                remark_id INTEGER NOT NULL REFERENCES remarks(id) ON DELETE CASCADE,
                action TEXT NOT NULL,
                old_status TEXT DEFAULT '',
                new_status TEXT DEFAULT '',
                message TEXT NOT NULL,
                attachment_doc_id INTEGER REFERENCES application_documents(id) ON DELETE SET NULL,
                actor_id INTEGER REFERENCES users(id),
                actor_name TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS document_templates (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                code TEXT NOT NULL UNIQUE,
                name_ru TEXT NOT NULL,
                name_kz TEXT NOT NULL,
                category TEXT NOT NULL,
                body_template TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS generated_documents (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                doc_kind TEXT NOT NULL CHECK(doc_kind IN ('contract', 'avr', 'conclusion', 'notice_accept', 'notice_return', 'remarks_summary')),
                doc_number TEXT NOT NULL,
                title TEXT NOT NULL,
                version INTEGER NOT NULL DEFAULT 1,
                rendered_text TEXT NOT NULL,
                docx_path TEXT NOT NULL,
                sha256_hash TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'draft',
                executor_signed INTEGER NOT NULL DEFAULT 0,
                customer_signed INTEGER NOT NULL DEFAULT 0,
                is_locked INTEGER NOT NULL DEFAULT 0,
                created_by INTEGER REFERENCES users(id),
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS document_signatures (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                generated_doc_id INTEGER NOT NULL REFERENCES generated_documents(id) ON DELETE CASCADE,
                party_role TEXT NOT NULL,
                signer_user_id INTEGER REFERENCES users(id),
                signer_name TEXT NOT NULL,
                signer_iin TEXT NOT NULL,
                signer_org TEXT DEFAULT '',
                signer_bin TEXT DEFAULT '',
                cert_serial TEXT NOT NULL,
                cert_issuer TEXT NOT NULL,
                doc_sha256 TEXT NOT NULL,
                signature_hex TEXT NOT NULL,
                signed_at TEXT NOT NULL,
                cert_pem TEXT NOT NULL DEFAULT ''
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS portal_outbox (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                correlation_id TEXT NOT NULL UNIQUE,
                event_type TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'queued',
                receipt_number TEXT DEFAULT '',
                attempts INTEGER NOT NULL DEFAULT 0,
                last_error TEXT DEFAULT '',
                created_at TEXT NOT NULL,
                sent_at TEXT DEFAULT ''
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS audit_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER REFERENCES users(id),
                actor_name TEXT NOT NULL,
                actor_role TEXT NOT NULL,
                actor_iin TEXT DEFAULT '',
                executor_id INTEGER,
                action TEXT NOT NULL,
                entity_type TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                details TEXT DEFAULT '',
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS application_chat_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                sender_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                sender_name TEXT NOT NULL,
                sender_role TEXT NOT NULL,
                sender_side TEXT NOT NULL CHECK(sender_side IN ('customer', 'executor', 'operator')),
                sender_org TEXT DEFAULT '',
                body TEXT NOT NULL,
                attachment_name TEXT DEFAULT '',
                attachment_path TEXT DEFAULT '',
                attachment_size INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE INDEX IF NOT EXISTS idx_app_chat_app_id ON application_chat_messages(application_id, id)
            """,
            """
            CREATE TABLE IF NOT EXISTS application_chat_reads (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                application_id INTEGER NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
                last_read_message_id INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (user_id, application_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS support_tickets (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ticket_number TEXT NOT NULL UNIQUE,
                requester_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                requester_name TEXT NOT NULL,
                requester_role TEXT NOT NULL,
                requester_iin TEXT DEFAULT '',
                requester_org TEXT DEFAULT '',
                application_id INTEGER REFERENCES applications(id) ON DELETE SET NULL,
                application_number TEXT DEFAULT '',
                category TEXT NOT NULL DEFAULT 'ecp',
                priority TEXT NOT NULL DEFAULT 'normal' CHECK(priority IN ('low', 'normal', 'high', 'critical')),
                subject TEXT NOT NULL,
                description TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'open' CHECK(status IN ('open', 'in_progress', 'waiting_user', 'resolved', 'closed')),
                assigned_to INTEGER REFERENCES users(id) ON DELETE SET NULL,
                assigned_name TEXT DEFAULT '',
                resolution_summary TEXT DEFAULT '',
                tech_context TEXT DEFAULT '',
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                resolved_at TEXT DEFAULT ''
            )
            """,
            """
            CREATE INDEX IF NOT EXISTS idx_support_tickets_status ON support_tickets(status, updated_at)
            """,
            """
            CREATE TABLE IF NOT EXISTS support_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ticket_id INTEGER NOT NULL REFERENCES support_tickets(id) ON DELETE CASCADE,
                sender_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                sender_name TEXT NOT NULL,
                sender_role TEXT NOT NULL,
                is_internal INTEGER NOT NULL DEFAULT 0,
                body TEXT NOT NULL,
                attachment_name TEXT DEFAULT '',
                attachment_path TEXT DEFAULT '',
                attachment_size INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE INDEX IF NOT EXISTS idx_support_messages_ticket ON support_messages(ticket_id, id)
            """,
            """
            CREATE TABLE IF NOT EXISTS support_ticket_reads (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                ticket_id INTEGER NOT NULL REFERENCES support_tickets(id) ON DELETE CASCADE,
                last_read_message_id INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (user_id, ticket_id)
            )
            """
    };
}
