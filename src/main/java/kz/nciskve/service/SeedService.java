package kz.nciskve.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static kz.nciskve.service.DatabaseService.asInt;
import static kz.nciskve.service.DatabaseService.asLong;
import static kz.nciskve.service.DatabaseService.str;

@Service
public class SeedService {

    private final DatabaseService db;
    private final DocGenService docGen;
    private final EcpService ecp;
    private final ObjectMapper objectMapper;

    public SeedService(DatabaseService db, DocGenService docGen, EcpService ecp, ObjectMapper objectMapper) {
        this.db = db;
        this.docGen = docGen;
        this.ecp = ecp;
        this.objectMapper = objectMapper;
    }

    private record DocTypeSeed(String code, String nameRu, String nameKz, String stage, int required, String formats, int maxMb, String desc, int sortOrder) {}

    private static final List<DocTypeSeed> DEFAULT_DOCUMENT_TYPES = List.of(
            new DocTypeSeed("TZ_PROJ", "Задание на проектирование", "Жобалауға арналған тапсырма", "application", 1, "pdf,docx", 30, "Утверждённое заказчиком задание на проектирование объекта", 10),
            new DocTypeSeed("APZ", "Архитектурно-планировочное задание (АПЗ)", "Сәулет-жоспарлау тапсырмасы (СЖТ)", "application", 1, "pdf,jpg,png", 30, "АПЗ, выданное уполномоченным органом архитектуры", 20),
            new DocTypeSeed("PZ", "Пояснительная записка (ПЗ)", "Түсіндірме жазба (ТЖ)", "application", 1, "pdf,docx", 50, "Общая пояснительная записка к проектной документации", 30),
            new DocTypeSeed("AR", "Архитектурные решения (АР)", "Сәулеттік шешімдер (СШ)", "application", 1, "pdf,dwg,zip", 100, "Планы этажей, фасады, разрезы и спецификации", 40),
            new DocTypeSeed("KR", "Конструктивные решения (КР)", "Конструктивтік шешімдер (КШ)", "application", 1, "pdf,dwg,zip", 100, "Расчёты и чертежи несущих конструкций и фундаментов", 50),
            new DocTypeSeed("SMETA", "Сметная документация", "Сметалық құжаттама", "application", 1, "pdf,xlsx,xls,zip", 50, "Сводный сметный расчёт стоимости строительства", 60),
            new DocTypeSeed("ENG_NET", "Инженерные сети (ВК, ОВ, ЭОМ)", "Инженерлік желілер (СҚ, ЖЖ, ЭЖ)", "application", 0, "pdf,dwg,zip", 100, "Водоснабжение, канализация, отопление, вентиляция, электроснабжение", 70),
            new DocTypeSeed("LAND_DOC", "Правоустанавливающие документы на земельный участок", "Жер учаскесіне құқық белгілейтін құжаттар", "application", 0, "pdf,jpg,png", 25, "Госакт на земельный участок / договор аренды", 80)
    );

    private record UserSeed(String key, String fullName, String iin, String entityType, String orgName, String orgBin,
                            String position, String role, Long executorId, Long customerId,
                            String attNo, String attValid, String sections, String conflicts) {}

    private void createSampleUploadedFile(Connection conn, long appId, String docTypeCode, String filename, String contentText, long userId, String userName) throws Exception {
        Map<String, Object> dt = db.queryOne(conn, "SELECT id, name_ru FROM document_types WHERE code = ?", docTypeCode);
        byte[] raw = contentText.getBytes(StandardCharsets.UTF_8);
        String sha = DocGenService.computeBytesSha256(raw);
        int dot = filename.lastIndexOf('.');
        String ext = (dot >= 0 && dot < filename.length() - 1) ? filename.substring(dot + 1) : "txt";
        Path stored = db.getUploadsDir().resolve("seed_" + appId + "_" + docTypeCode.toLowerCase() + "." + ext);
        Files.write(stored, raw);
        db.update(
                conn,
                """
                INSERT INTO application_documents (
                    application_id, doc_type_id, doc_type_name, original_filename, stored_path,
                    file_format, file_size, sha256_hash, version, classification,
                    uploaded_by, uploaded_by_name, notes, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 'confidential', ?, ?, 'Загружено при подаче заявки', ?)
                """,
                appId, dt.get("id"), dt.get("name_ru"), filename, stored.toString(),
                ext, raw.length, sha, userId, userName, DatabaseService.utcNow()
        );
    }

    private void signSeedDoc(Connection conn, long gdocId, String partyRole, Map<String, Object> userRow, String appNumber) throws Exception {
        Map<String, Object> gdoc = db.queryOne(conn, "SELECT * FROM generated_documents WHERE id = ?", gdocId);
        String p12PathStr = str(userRow.get("demo_p12_path"));
        Path p12Path = !p12PathStr.isEmpty() ? Path.of(p12PathStr) : null;
        Map<String, String> sig = ecp.signHashWithP12(str(gdoc.get("sha256_hash")), p12Path, null, "123456");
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
                gdocId,
                partyRole,
                userRow.get("id"),
                userRow.get("full_name"),
                userRow.get("iin"),
                str(userRow.get("org_name")),
                str(userRow.get("org_bin")),
                sig.get("cert_serial"),
                sig.get("cert_issuer"),
                gdoc.get("sha256_hash"),
                sig.get("signature_hex"),
                now,
                sig.get("cert_pem")
        );

        int execSigned = (asInt(gdoc.get("executor_signed")) == 1 || "executor".equals(partyRole) || "signer".equals(partyRole)) ? 1 : 0;
        int custSigned = (asInt(gdoc.get("customer_signed")) == 1 || "customer".equals(partyRole)) ? 1 : 0;
        String status;
        if ("conclusion".equals(str(gdoc.get("doc_kind"))) || (execSigned == 1 && custSigned == 1)) {
            status = "fully_signed";
        } else if (execSigned == 1) {
            status = "executor_signed";
        } else {
            status = "customer_signed";
        }

        db.update(
                conn,
                "UPDATE generated_documents SET executor_signed=?, customer_signed=?, status=?, is_locked=1 WHERE id=?",
                execSigned, custSigned, status, gdocId
        );

        List<Map<String, Object>> allSigs = db.queryList(
                conn,
                "SELECT * FROM document_signatures WHERE generated_doc_id=? ORDER BY id",
                gdocId
        );
        docGen.writeDocxDocument(
                Path.of(str(gdoc.get("docx_path"))),
                str(gdoc.get("title")),
                str(gdoc.get("doc_number")),
                appNumber,
                str(gdoc.get("rendered_text")),
                str(gdoc.get("sha256_hash")),
                allSigs
        );
    }

    public void seedIfEmpty() {
        db.initDb();
        db.inTransactionVoid(conn -> {
            if (db.queryLong(conn, "SELECT COUNT(*) FROM executors") == 0) {
                seedInitialData(conn);
            }
            ensureTechSupportAndSampleCommunication(conn);
        });
    }

    private void seedInitialData(Connection conn) throws Exception {
            String now = DatabaseService.utcNow();

            // 1. Шаблоны автоматизации документов
            for (var entry : DocGenService.DEFAULT_TEMPLATES.entrySet()) {
                var tpl = entry.getValue();
                db.update(
                        conn,
                        """
                        INSERT INTO document_templates (code, name_ru, name_kz, category, body_template, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        entry.getKey(), tpl.nameRu(), tpl.nameKz(), tpl.category(), tpl.bodyTemplate(), now
                );
            }

            // 2. Справочник определённых документов
            for (DocTypeSeed dt : DEFAULT_DOCUMENT_TYPES) {
                db.update(
                        conn,
                        """
                        INSERT INTO document_types (
                            code, name_ru, name_kz, stage, is_required, allowed_formats,
                            max_size_mb, description, sort_order, is_active, created_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                        """,
                        dt.code(), dt.nameRu(), dt.nameKz(), dt.stage(), dt.required(),
                        dt.formats(), dt.maxMb(), dt.desc(), dt.sortOrder(), now
                );
            }

            // 3. База данных Исполнителей
            long ex1Id = db.insert(
                    conn,
                    """
                    INSERT INTO executors (
                        name, bin, accreditation_no, accreditation_valid_until, director_name, director_iin,
                        specializations, region, address, phone, email, bank_name, iban, bik, status, rating, created_at
                    )
                    VALUES (
                        'ТОО «АстанаЭкспертПроект»', '160440012345', 'АКК-РК-00142', '2029-06-30',
                        'Касымов Ержан Нурланович', '780412300114',
                        'Гражданское строительство, Жилые комплексы, Общественные здания, Сметная часть',
                        'г. Астана', 'г. Астана, пр. Мангилик Ел, 55/20, оф. 402', '+7 (7172) 55-41-20',
                        'office@astanaexpert.kz', 'АО «Народный Банк Казахстана»', 'KZ486017111000014255', 'HSBKKZKX',
                        'active', 4.9, ?
                    )
                    """,
                    now
            );

            long ex2Id = db.insert(
                    conn,
                    """
                    INSERT INTO executors (
                        name, bin, accreditation_no, accreditation_valid_until, director_name, director_iin,
                        specializations, region, address, phone, email, bank_name, iban, bik, status, rating, created_at
                    )
                    VALUES (
                        'ТОО «АлматыСараптама Групп»', '180740054321', 'АКК-РК-00289', '2028-11-15',
                        'Бекмуратов Серик Канатович', '810922350412',
                        'Сейсмостойкое строительство, Промышленные объекты, Инженерная инфраструктура',
                        'г. Алматы', 'г. Алматы, пр. Аль-Фараби, 77/7, БЦ Esentai', '+7 (727) 311-88-90',
                        'info@almatysaraptama.kz', 'АО «Банк ЦентрКредит»', 'KZ918562203109887412', 'KCJBKZKX',
                        'active', 4.8, ?
                    )
                    """,
                    now
            );

            // 4. База данных Заказчиков
            long c1Id = db.insert(
                    conn,
                    """
                    INSERT INTO customers (
                        entity_type, name, iin_bin, director_name, director_iin, region, address,
                        phone, email, bank_name, iban, bik, status, created_at
                    )
                    VALUES (
                        'legal', 'ТОО «BI Urban Development»', '190540088112',
                        'Нурланов Даурен Болатович', '850318302190',
                        'г. Астана', 'г. Астана, ул. Сыганак, 47, БЦ Евроцентр', '+7 (701) 555-20-10',
                        'd.nurlanov@biurban.kz', 'АО «ForteBank»', 'KZ2296502F0008451230', 'IRTYKZKA', 'active', ?
                    )
                    """,
                    now
            );

            long c2Id = db.insert(
                    conn,
                    """
                    INSERT INTO customers (
                        entity_type, name, iin_bin, director_name, director_iin, region, address,
                        phone, email, bank_name, iban, bik, status, created_at
                    )
                    VALUES (
                        'individual', 'Ахметов Марат Ерланович', '880514301245',
                        '', '', 'г. Алматы', 'г. Алматы, Бостандыкский р-н, ул. Розыбакиева, 125',
                        '+7 (707) 412-90-33', 'marat.akhmetov@mail.kz',
                        'АО «Kaspi Bank»', 'KZ77722C000018845921', 'CASPKZKA', 'active', ?
                    )
                    """,
                    now
            );

            long c3Id = db.insert(
                    conn,
                    """
                    INSERT INTO customers (
                        entity_type, name, iin_bin, director_name, director_iin, region, address,
                        phone, email, bank_name, iban, bik, status, created_at
                    )
                    VALUES (
                        'legal', 'АО «КазСтройИнвест»', '050340009911',
                        'Оспанов Кайрат Муратович', '761108300912',
                        'г. Шымкент', 'г. Шымкент, пр. Тауке хана, 88', '+7 (7252) 44-19-02',
                        'info@kazstroyinvest.kz', 'АО «Народный Банк Казахстана»', 'KZ146010291000221144', 'HSBKKZKX', 'active', ?
                    )
                    """,
                    now
            );

            db.insert(
                    conn,
                    """
                    INSERT INTO customers (
                        entity_type, name, iin_bin, director_name, director_iin, region, address,
                        phone, email, bank_name, iban, bik, status, created_at
                    )
                    VALUES (
                        'individual', 'Смагулова Айгерим Талгатовна', '921103450918',
                        '', '', 'г. Астана', 'г. Астана, р-н Есиль, ул. Туркестан, 16',
                        '+7 (775) 890-14-77', 'a.smagulova@inbox.kz',
                        'АО «Kaspi Bank»', 'KZ55722C000049102311', 'CASPKZKA', 'active', ?
                    )
                    """,
                    now
            );

            // 5. Пользователи всех ролей с реальными .p12 сертификатами ЭЦП
            List<UserSeed> seedUsers = List.of(
                    new UserSeed("cust_ul", "Нурланов Даурен Болатович", "850318302190", "legal", "ТОО «BI Urban Development»", "190540088112", "Генеральный директор", "customer", null, c1Id, "", "", "", ""),
                    new UserSeed("cust_fl", "Ахметов Марат Ерланович", "880514301245", "individual", "", "", "Физическое лицо (Заказчик)", "customer", null, c2Id, "", "", "", ""),
                    new UserSeed("exec1_signer", "Касымов Ержан Нурланович", "780412300114", "legal", "ТОО «АстанаЭкспертПроект»", "160440012345", "Директор / Подписант", "signer", ex1Id, null, "АЭ-00102", "2029-12-31", "Сводная экспертиза", ""),
                    new UserSeed("exec1_lead", "Сейткалиева Динара Аскаровна", "830725401823", "legal", "ТОО «АстанаЭкспертПроект»", "160440012345", "Руководитель экспертной группы", "group_lead", ex1Id, null, "АЭ-00418", "2028-10-01", "АР, КР, ПЗ", ""),
                    new UserSeed("exec1_expert", "Тлеубергенов Азамат Серикович", "870119300511", "legal", "ТОО «АстанаЭкспертПроект»", "160440012345", "Эксперт по разделу АР/КР", "expert", ex1Id, null, "АЭ-00791", "2028-08-20", "АР, КР, Конструкции", "990140000999"),
                    new UserSeed("exec1_expert2", "Жумабаева Ляззат Маратовна", "841205450229", "legal", "ТОО «АстанаЭкспертПроект»", "160440012345", "Эксперт сметного раздела", "expert", ex1Id, null, "АЭ-00834", "2029-03-15", "Сметная документация, Инженерные сети", ""),
                    new UserSeed("exec2_signer", "Бекмуратов Серик Канатович", "810922350412", "legal", "ТОО «АлматыСараптама Групп»", "180740054321", "Директор / Подписант", "signer", ex2Id, null, "АЭ-00550", "2029-05-01", "Сейсмостойкость, КР", ""),
                    new UserSeed("sys_admin", "Искаков Тимур Русланович", "890611300412", "legal", "Палата экспертных организаций (СРО)", "150140000101", "Системный администратор оператора", "sys_admin", null, null, "", "", "", ""),
                    new UserSeed("auditor", "Кусаинова Асель Кайратовна", "860815400719", "legal", "Палата экспертных организаций (СРО)", "150140000101", "Аудитор / контролёр", "auditor", null, null, "", "", "", ""),
                    new UserSeed("tech_support", "Абдрахманов Руслан Серикович", "910420300777", "legal", "Служба технической поддержки НЦИС-КВЭ", "150140000101", "Инженер технической поддержки", "tech_support", null, null, "", "", "", "")
            );

            Map<String, Map<String, Object>> usersByKey = new LinkedHashMap<>();
            for (UserSeed u : seedUsers) {
                Path p12File = db.getKeysDir().resolve("demo_" + u.key() + "_" + u.iin() + ".p12");
                Map<String, String> cert = ecp.generateDemoP12(p12File, u.fullName(), u.iin(), u.entityType(), u.orgName(), u.orgBin(), "123456");
                long uid = db.insert(
                        conn,
                        """
                        INSERT INTO users (
                            full_name, iin, entity_type, org_name, org_bin, position, role,
                            executor_id, customer_id, certificate_serial, certificate_issuer,
                            certificate_valid_to, demo_p12_path, demo_p12_password,
                            attestation_no, attestation_valid_until, expert_sections, conflict_orgs,
                            email, phone, is_active, created_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '123456', ?, ?, ?, ?, '', '', 1, ?)
                        """,
                        u.fullName(), u.iin(), u.entityType(), u.orgName(), u.orgBin(), u.position(), u.role(),
                        u.executorId(), u.customerId(), cert.get("serial"), cert.get("issuer"), cert.get("valid_to"), cert.get("path"),
                        u.attNo(), u.attValid(), u.sections(), u.conflicts(), now
                );
                usersByKey.put(u.key(), db.queryOne(conn, "SELECT * FROM users WHERE id = ?", uid));
            }

            long custUlId = asLong(usersByKey.get("cust_ul").get("id"));
            String custUlName = str(usersByKey.get("cust_ul").get("full_name"));
            long custFlId = asLong(usersByKey.get("cust_fl").get("id"));
            String custFlName = str(usersByKey.get("cust_fl").get("full_name"));
            long exec1SignerId = asLong(usersByKey.get("exec1_signer").get("id"));
            long exec1LeadId = asLong(usersByKey.get("exec1_lead").get("id"));
            long exec1ExpId = asLong(usersByKey.get("exec1_expert").get("id"));
            String exec1ExpName = str(usersByKey.get("exec1_expert").get("full_name"));
            long exec1Exp2Id = asLong(usersByKey.get("exec1_expert2").get("id"));
            String exec1Exp2Name = str(usersByKey.get("exec1_expert2").get("full_name"));
            long sysAdminId = asLong(usersByKey.get("sys_admin").get("id"));
            String sysAdminName = str(usersByKey.get("sys_admin").get("full_name"));

            // 6. Заявка 1: ЗАВЕРШЕНО
            var app1 = insertApp(conn, "Многоквартирный жилой комплекс «Нурлы Орда» (блок А, 16 этажей)",
                    "г. Астана, р-н Есиль, ул. Туран, уч. 44", "г. Астана", "ТОО «КазГрадПроект»", "140240011882",
                    "Рабочий проект (РП)", "Комплексная вневедомственная экспертиза",
                    2850000000.0, 4200000.0, 30,
                    "Жилой комплекс комфорт-класса со встроенным паркингом и детским садом на 120 мест.",
                    c1Id, ex1Id, "completed", "approved", "EPSD-2026-00001", custUlId, now);
            for (String[] pair : new String[][]{
                    {"TZ_PROJ", "Задание_на_проектирование_НурлыОрда.pdf"}, {"APZ", "АПЗ_044_Астана.pdf"},
                    {"PZ", "Пояснительная_записка_РП.pdf"}, {"AR", "Раздел_АР_БлокА.pdf"},
                    {"KR", "Раздел_КР_Фундамент.pdf"}, {"SMETA", "Сводный_сметный_расчет.xlsx"}}) {
                createSampleUploadedFile(conn, app1.id(), pair[0], pair[1], "Демо-файл " + pair[1] + " по заявке " + app1.num(), custUlId, custUlName);
            }
            db.update(conn,
                    "INSERT INTO expert_assignments (application_id, expert_id, section_code, section_name, basis, due_date, status, assigned_by, created_at) VALUES (?, ?, 'АР/КР', 'Архитектурные и конструктивные решения', 'Приказ №12-Э', '2026-11-25', 'approved', ?, ?)",
                    app1.id(), exec1ExpId, exec1LeadId, now);
            var cDoc1 = docGen.generateDocumentForApplication(conn, app1.id(), "contract", exec1SignerId, null);
            signSeedDoc(conn, asLong(cDoc1.get("id")), "executor", usersByKey.get("exec1_signer"), app1.num());
            signSeedDoc(conn, asLong(cDoc1.get("id")), "customer", usersByKey.get("cust_ul"), app1.num());
            var ezDoc1 = docGen.generateDocumentForApplication(conn, app1.id(), "conclusion", exec1SignerId, null);
            signSeedDoc(conn, asLong(ezDoc1.get("id")), "signer", usersByKey.get("exec1_signer"), app1.num());
            var avrDoc1 = docGen.generateDocumentForApplication(conn, app1.id(), "avr", exec1SignerId, null);
            signSeedDoc(conn, asLong(avrDoc1.get("id")), "executor", usersByKey.get("exec1_signer"), app1.num());
            signSeedDoc(conn, asLong(avrDoc1.get("id")), "customer", usersByKey.get("cust_ul"), app1.num());
            db.update(conn,
                    "INSERT INTO portal_outbox (application_id, correlation_id, event_type, payload_json, status, receipt_number, attempts, created_at, sent_at) VALUES (?, ?, 'SUBMIT_CONCLUSION', ?, 'delivered', 'KZ-EPSD-9841A20C', 1, ?, ?)",
                    app1.id(), "PORTAL-SEED-0001",
                    objectMapper.writeValueAsString(Map.of("application_number", app1.num(), "conclusion", ezDoc1.get("doc_number"))),
                    now, now);

            // Заявка 2: ПОДПИСАНИЕ АВР
            var app2 = insertApp(conn, "Общеобразовательная школа на 1200 мест в мкр. «Жагалау-4»",
                    "г. Астана, р-н Нура, ул. Е-320, уч. 18", "г. Астана", "ТОО «АрхСтройИнжиниринг»", "170840033219",
                    "Рабочий проект (РП)", "Комплексная вневедомственная экспертиза",
                    4100000000.0, 5600000.0, 35,
                    "Современный школьный комплекс со спортивным залом и лабораториями.",
                    c1Id, ex1Id, "avr_signing", "approved", "EPSD-2026-00002", custUlId, now);
            for (String[] pair : new String[][]{
                    {"TZ_PROJ", "ТЗ_Школа_1200.pdf"}, {"APZ", "АПЗ_Жагалау4.pdf"},
                    {"PZ", "ПЗ_Школа.pdf"}, {"AR", "АР_Школа.pdf"},
                    {"KR", "КР_Школа.pdf"}, {"SMETA", "Смета_Школа.xlsx"}}) {
                createSampleUploadedFile(conn, app2.id(), pair[0], pair[1], "Демо-файл " + pair[1] + " по заявке " + app2.num(), custUlId, custUlName);
            }
            var cDoc2 = docGen.generateDocumentForApplication(conn, app2.id(), "contract", exec1SignerId, null);
            signSeedDoc(conn, asLong(cDoc2.get("id")), "executor", usersByKey.get("exec1_signer"), app2.num());
            signSeedDoc(conn, asLong(cDoc2.get("id")), "customer", usersByKey.get("cust_ul"), app2.num());
            var ezDoc2 = docGen.generateDocumentForApplication(conn, app2.id(), "conclusion", exec1SignerId, null);
            signSeedDoc(conn, asLong(ezDoc2.get("id")), "signer", usersByKey.get("exec1_signer"), app2.num());
            var avrDoc2 = docGen.generateDocumentForApplication(conn, app2.id(), "avr", exec1SignerId, null);
            signSeedDoc(conn, asLong(avrDoc2.get("id")), "executor", usersByKey.get("exec1_signer"), app2.num());

            // Заявка 3: В ПРОЦЕССЕ РАБОТЫ
            var app3 = insertApp(conn, "Административно-деловой центр «Есиль Плаза»",
                    "г. Астана, пр. Кабанбай батыра, 28", "г. Астана", "ТОО «НурПроектСтрой»", "120940077123",
                    "Проект (П)", "Комплексная вневедомственная экспертиза",
                    1950000000.0, 2900000.0, 30,
                    "10-этажный бизнес-центр класса А с подземным паркингом на 140 машиномест.",
                    c1Id, ex1Id, "in_progress", "approved", "EPSD-2026-00003", custUlId, now);
            for (String[] pair : new String[][]{
                    {"TZ_PROJ", "ТЗ_ЕсильПлаза.pdf"}, {"APZ", "АПЗ_ЕсильПлаза.pdf"},
                    {"PZ", "ПЗ_ЕсильПлаза.pdf"}, {"AR", "АР_ЕсильПлаза_v1.pdf"},
                    {"KR", "КР_ЕсильПлаза_v1.pdf"}, {"SMETA", "Смета_ЕсильПлаза.xlsx"}}) {
                createSampleUploadedFile(conn, app3.id(), pair[0], pair[1], "Демо-файл " + pair[1], custUlId, custUlName);
            }
            var cDoc3 = docGen.generateDocumentForApplication(conn, app3.id(), "contract", exec1SignerId, null);
            signSeedDoc(conn, asLong(cDoc3.get("id")), "executor", usersByKey.get("exec1_signer"), app3.num());
            signSeedDoc(conn, asLong(cDoc3.get("id")), "customer", usersByKey.get("cust_ul"), app3.num());
            db.update(conn,
                    "INSERT INTO expert_assignments (application_id, expert_id, section_code, section_name, basis, due_date, status, assigned_by, created_at) VALUES (?, ?, 'АР/КР', 'Архитектурные и конструктивные решения', 'Распоряжение №24', '2026-12-22', 'in_review', ?, ?)",
                    app3.id(), exec1ExpId, exec1LeadId, now);
            db.update(conn,
                    "INSERT INTO expert_assignments (application_id, expert_id, section_code, section_name, basis, due_date, status, assigned_by, created_at) VALUES (?, ?, 'СМЕТА', 'Сметная документация', 'Распоряжение №24', '2026-12-24', 'in_review', ?, ?)",
                    app3.id(), exec1Exp2Id, exec1LeadId, now);

            long rem1 = db.insert(conn,
                    """
                    INSERT INTO remarks (application_id, section_name, document_version, sheet_node, category, normative_basis, summary, due_date, status, author_id, author_name, created_at, updated_at)
                    VALUES (?, 'Архитектурные решения (АР)', 1, 'Лист АР-07, эвакуационный выход', 'Критическое', 'СН РК 2.02-01-2023 п. 5.2.4',
                            'Ширина эвакуационного выхода на 2-м этаже указана 1,0 м при расчётной норме не менее 1,2 м для общественных зданий.',
                            '2026-12-18', 'sent', ?, ?, ?, ?)
                    """,
                    app3.id(), exec1ExpId, exec1ExpName, now, now);
            db.update(conn,
                    "INSERT INTO remark_history (remark_id, action, old_status, new_status, message, actor_id, actor_name, created_at) VALUES (?, 'created', '', 'sent', 'Сформировано и направлено критическое замечание по ширине эвакуационного выхода.', ?, ?, ?)",
                    rem1, exec1ExpId, exec1ExpName, now);

            long rem2 = db.insert(conn,
                    """
                    INSERT INTO remarks (application_id, section_name, document_version, sheet_node, category, normative_basis, summary, due_date, status, author_id, author_name, created_at, updated_at)
                    VALUES (?, 'Сметная документация', 1, 'Локальная смета №02-01', 'Нормативное несоответствие', 'СН РК 8.02-02-2022',
                            'Применён устаревший коэффициент индексации цен на бетонные работы за 2025 год.',
                            '2026-12-19', 'answered', ?, ?, ?, ?)
                    """,
                    app3.id(), exec1Exp2Id, exec1Exp2Name, now, now);
            db.update(conn,
                    "INSERT INTO remark_history (remark_id, action, old_status, new_status, message, actor_id, actor_name, created_at) VALUES (?, 'created', '', 'sent', 'Направлено замечание по коэффициенту индексации.', ?, ?, ?)",
                    rem2, exec1Exp2Id, exec1Exp2Name, now);
            db.update(conn,
                    "INSERT INTO remark_history (remark_id, action, old_status, new_status, message, actor_id, actor_name, created_at) VALUES (?, 'customer_response', 'sent', 'answered', 'Локальная смета №02-01 пересчитана по актуальным индексам 2026 года, исправленный файл подготовлен.', ?, ?, ?)",
                    rem2, custUlId, custUlName, now);

            // Заявка 4: ПОДПИСАНИЕ ДОГОВОРА
            var app4 = insertApp(conn, "Логистический складской комплекс класса A «Шымкент Хаб»",
                    "г. Шымкент, Индустриальная зона «Тассай», уч. 9", "г. Шымкент", "ТОО «ЮгПроектПром»", "150540044102",
                    "Рабочий проект (РП)", "Комплексная вневедомственная экспертиза",
                    1420000000.0, 2150000.0, 25,
                    "Складской терминал площадью 12 000 кв.м с температурным режимом хранения.",
                    c3Id, ex1Id, "contract_signing", "approved", "", custUlId, now);
            for (String[] pair : new String[][]{
                    {"TZ_PROJ", "ТЗ_ШымкентХаб.pdf"}, {"APZ", "АПЗ_Тассай.pdf"},
                    {"PZ", "ПЗ_Склад.pdf"}, {"AR", "АР_Склад.pdf"},
                    {"KR", "КР_Склад.pdf"}, {"SMETA", "Смета_Склад.xlsx"}}) {
                createSampleUploadedFile(conn, app4.id(), pair[0], pair[1], "Демо-файл " + pair[1], sysAdminId, sysAdminName);
            }
            docGen.generateDocumentForApplication(conn, app4.id(), "contract", exec1SignerId, null);

            // Заявка 5: ЗАЯВКА (ФЛ -> Исполнитель №2)
            var app5 = insertApp(conn, "Строительство 3-этажного коммерческого здания (кафе и мини-офисы)",
                    "г. Алматы, Бостандыкский р-н, ул. Жандосова, 64Б", "г. Алматы", "ИП «АлматыАрхДизайн»", "900412300881",
                    "Рабочий проект (РП)", "Экспертиза технически несложных объектов",
                    185000000.0, 680000.0, 20,
                    "Коммерческое здание из монолитного железобетона с учётом сейсмичности 9 баллов.",
                    c2Id, ex2Id, "application", "pending", "", custUlId, now);
            for (String[] pair : new String[][]{
                    {"TZ_PROJ", "ТЗ_Коммерческое_здание.pdf"}, {"APZ", "АПЗ_Алматы.pdf"},
                    {"PZ", "Пояснительная_записка.pdf"}, {"AR", "АР_Чертежи.pdf"}}) {
                createSampleUploadedFile(conn, app5.id(), pair[0], pair[1], "Демо-файл " + pair[1], custFlId, custFlName);
            }
            db.update(conn,
                    "INSERT INTO portal_outbox (application_id, correlation_id, event_type, payload_json, status, created_at) VALUES (?, ?, 'REGISTER_PROJECT', ?, 'queued', ?)",
                    app5.id(), "PORTAL-SEED-0005",
                    objectMapper.writeValueAsString(Map.of("application_number", app5.num(), "title", "Коммерческое здание Алматы")),
                    now);

            db.logAudit(conn, usersByKey.get("sys_admin"), "SYSTEM_INIT", "system", "NCIS-KVE",
                    "Инициализирована демо-база НЦИС-КВЭ (2 экспертные организации, 4 заказчика, 5 заявок)");
    }

    private void ensureTechSupportAndSampleCommunication(Connection conn) throws Exception {
        String now = DatabaseService.utcNow();

        // 1. Гарантируем наличие отдельного аккаунта технической поддержки (в том числе для существующих БД)
        Map<String, Object> supportUser = db.queryOne(
                conn,
                "SELECT * FROM users WHERE role = 'tech_support' AND is_active = 1 ORDER BY id LIMIT 1"
        );
        if (supportUser == null) {
            String fullName = "Абдрахманов Руслан Серикович";
            String iin = "910420300777";
            String orgName = "Служба технической поддержки НЦИС-КВЭ";
            String orgBin = "150140000101";
            Path p12File = db.getKeysDir().resolve("demo_tech_support_" + iin + ".p12");
            Map<String, String> cert = ecp.generateDemoP12(p12File, fullName, iin, "legal", orgName, orgBin, "123456");
            long uid = db.insert(
                    conn,
                    """
                    INSERT INTO users (
                        full_name, iin, entity_type, org_name, org_bin, position, role,
                        executor_id, customer_id, certificate_serial, certificate_issuer,
                        certificate_valid_to, demo_p12_path, demo_p12_password,
                        attestation_no, attestation_valid_until, expert_sections, conflict_orgs,
                        email, phone, is_active, created_at
                    )
                    VALUES (?, ?, 'legal', ?, ?, 'Инженер технической поддержки', 'tech_support',
                            NULL, NULL, ?, ?, ?, ?, '123456', '', '', '', '',
                            'support@ncis-kve.kz', '+7 (7172) 55-00-99', 1, ?)
                    """,
                    fullName, iin, orgName, orgBin,
                    cert.get("serial"), cert.get("issuer"), cert.get("valid_to"), cert.get("path"), now
            );
            supportUser = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", uid);
            db.logAudit(conn, supportUser, "SUPPORT_ACCOUNT_INIT", "user", uid,
                    "Создан отдельный аккаунт технической поддержки НЦИС-КВЭ");
        } else if (str(supportUser.get("email")).isEmpty()) {
            db.update(
                    conn,
                    "UPDATE users SET email = 'support@ncis-kve.kz', phone = '+7 (7172) 55-00-99' WHERE id = ?",
                    supportUser.get("id")
            );
            supportUser = db.queryOne(conn, "SELECT * FROM users WHERE id = ?", supportUser.get("id"));
        }

        // 2. Демо-сообщения чата между заказчиком и исполнителем (если таблица пуста)
        if (db.queryLong(conn, "SELECT COUNT(*) FROM application_chat_messages") == 0) {
            Map<String, Object> appInProg = db.queryOne(conn, "SELECT * FROM applications WHERE status = 'in_progress' ORDER BY id LIMIT 1");
            Map<String, Object> custUl = db.queryOne(conn, "SELECT * FROM users WHERE role = 'customer' AND entity_type = 'legal' ORDER BY id LIMIT 1");
            Map<String, Object> execLead = db.queryOne(conn, "SELECT * FROM users WHERE role = 'group_lead' ORDER BY id LIMIT 1");
            Map<String, Object> execExpert = db.queryOne(conn, "SELECT * FROM users WHERE role = 'expert' ORDER BY id LIMIT 1");

            if (appInProg != null && custUl != null && execLead != null) {
                long appId = asLong(appInProg.get("id"));
                db.update(
                        conn,
                        """
                        INSERT INTO application_chat_messages (
                            application_id, sender_id, sender_name, sender_role, sender_side, sender_org, body, created_at
                        )
                        VALUES (?, ?, ?, ?, 'customer', ?, ?, ?)
                        """,
                        appId, custUl.get("id"), custUl.get("full_name"), custUl.get("role"),
                        str(custUl.get("org_name")),
                        "Добрый день! Подскажите, пожалуйста, по разделу АР — нужно ли загрузить обновлённый план 2-го этажа отдельным файлом или в общем томе?",
                        now
                );
                db.update(
                        conn,
                        """
                        INSERT INTO application_chat_messages (
                            application_id, sender_id, sender_name, sender_role, sender_side, sender_org, body, created_at
                        )
                        VALUES (?, ?, ?, ?, 'executor', ?, ?, ?)
                        """,
                        appId, execLead.get("id"), execLead.get("full_name"), execLead.get("role"),
                        str(execLead.get("org_name")),
                        "Здравствуйте! Лучше загрузить обновлённый том АР новой версией (v2) в чек-листе документов, чтобы сохранилась история SHA-256 и эксперт сразу увидел изменения.",
                        now
                );
                if (execExpert != null) {
                    db.update(
                            conn,
                            """
                            INSERT INTO application_chat_messages (
                                application_id, sender_id, sender_name, sender_role, sender_side, sender_org, body, created_at
                            )
                            VALUES (?, ?, ?, ?, 'executor', ?, ?, ?)
                            """,
                            appId, execExpert.get("id"), execExpert.get("full_name"), execExpert.get("role"),
                            str(execExpert.get("org_name")),
                            "Коллеги, подтверждаю: после загрузки v2 раздела АР проверю ширину эвакуационного выхода в течение рабочего дня.",
                            now
                    );
                }
            }
        }

        // 3. Демо-обращения в техподдержку (если таблица пуста)
        if (db.queryLong(conn, "SELECT COUNT(*) FROM support_tickets") == 0 && supportUser != null) {
            Map<String, Object> custFl = db.queryOne(conn, "SELECT * FROM users WHERE role = 'customer' AND entity_type = 'individual' ORDER BY id LIMIT 1");
            Map<String, Object> execExpert = db.queryOne(conn, "SELECT * FROM users WHERE role = 'expert' ORDER BY id LIMIT 1");
            Map<String, Object> app3 = db.queryOne(conn, "SELECT id, application_number FROM applications WHERE status = 'in_progress' ORDER BY id LIMIT 1");

            if (custFl != null) {
                int seq1 = db.nextSequence(conn, "sup_2026");
                String num1 = String.format("SUP-2026-%05d", seq1);
                String desc1 = "При попытке подписать договор собственным файлом ЭЦП .p12 появляется ошибка проверки пароля. Подскажите, какие алгоритмы сертификатов НУЦ РК поддерживаются?";
                long t1 = db.insert(
                        conn,
                        """
                        INSERT INTO support_tickets (
                            ticket_number, requester_id, requester_name, requester_role, requester_iin, requester_org,
                            category, priority, subject, description, status, created_at, updated_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, 'ecp', 'high', ?, ?, 'open', ?, ?)
                        """,
                        num1, custFl.get("id"), custFl.get("full_name"), custFl.get("role"),
                        str(custFl.get("iin")), "Физическое лицо",
                        "Ошибка при подписании ЭЦП файлом .p12",
                        desc1, now, now
                );
                db.update(
                        conn,
                        """
                        INSERT INTO support_messages (ticket_id, sender_id, sender_name, sender_role, is_internal, body, created_at)
                        VALUES (?, ?, ?, ?, 0, ?, ?)
                        """,
                        t1, custFl.get("id"), custFl.get("full_name"), custFl.get("role"), desc1, now
                );
            }

            if (execExpert != null) {
                int seq2 = db.nextSequence(conn, "sup_2026");
                String num2 = String.format("SUP-2026-%05d", seq2);
                String desc2 = "По заявке не получается загрузить сметный архив .zip размером 55 МБ — система пишет о превышении лимита.";
                long t2 = db.insert(
                        conn,
                        """
                        INSERT INTO support_tickets (
                            ticket_number, requester_id, requester_name, requester_role, requester_iin, requester_org,
                            application_id, application_number, category, priority, subject, description,
                            status, assigned_to, assigned_name, created_at, updated_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'documents', 'normal', ?, ?, 'in_progress', ?, ?, ?, ?)
                        """,
                        num2, execExpert.get("id"), execExpert.get("full_name"), execExpert.get("role"),
                        str(execExpert.get("iin")), str(execExpert.get("org_name")),
                        app3 != null ? app3.get("id") : null,
                        app3 != null ? str(app3.get("application_number")) : "",
                        "Превышен лимит размера для сметного архива",
                        desc2, supportUser.get("id"), supportUser.get("full_name"), now, now
                );
                db.update(
                        conn,
                        """
                        INSERT INTO support_messages (ticket_id, sender_id, sender_name, sender_role, is_internal, body, created_at)
                        VALUES (?, ?, ?, ?, 0, ?, ?)
                        """,
                        t2, execExpert.get("id"), execExpert.get("full_name"), execExpert.get("role"), desc2, now
                );
                db.update(
                        conn,
                        """
                        INSERT INTO support_messages (ticket_id, sender_id, sender_name, sender_role, is_internal, body, created_at)
                        VALUES (?, ?, ?, ?, 0, ?, ?)
                        """,
                        t2, supportUser.get("id"), supportUser.get("full_name"), supportUser.get("role"),
                        "Здравствуйте! Взял обращение в работу. Для типа документа «Сметная документация» установлен лимит 50 МБ. Можно разбить архив или увеличить лимит в разделе «Документы и шаблоны». Подскажите, актуально ли увеличение лимита до 100 МБ?",
                        now
                );
            }
        }
    }

    private record AppRef(long id, String num) {}

    private AppRef insertApp(Connection conn, String title, String addr, String region, String designer, String dBin,
                             String stage, String expType, double est, double amt, int days, String desc,
                             long custId, long execId, String status, String compStatus, String portalId,
                             long createdBy, String now) throws Exception {
        int seq = db.nextSequence(conn, "app_2026");
        String num = String.format("КВЭ-2026-%05d", seq);
        long id = db.insert(
                conn,
                """
                INSERT INTO applications (
                    application_number, system_uuid, portal_project_id, title, object_address, region,
                    designer_name, designer_bin, project_stage, expertise_type,
                    estimated_cost, contract_amount, deadline_days, description,
                    customer_id, executor_id, status, completeness_status,
                    completeness_comment, created_by, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', ?, ?, ?)
                """,
                num, UUID.randomUUID().toString(), portalId, title, addr, region, designer, dBin,
                stage, expType, est, amt, days, desc, custId, execId,
                status, compStatus, createdBy, now, now
        );
        return new AppRef(id, num);
    }
}
