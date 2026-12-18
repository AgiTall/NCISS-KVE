package kz.nciskve.service;

import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static kz.nciskve.service.DatabaseService.asDouble;
import static kz.nciskve.service.DatabaseService.asInt;
import static kz.nciskve.service.DatabaseService.str;

@Service
public class DocGenService {

    public record TemplateDef(String nameRu, String nameKz, String category, String bodyTemplate) {
    }

    public static final Map<String, TemplateDef> DEFAULT_TEMPLATES = new LinkedHashMap<>();

    static {
        DEFAULT_TEMPLATES.put("contract", new TemplateDef(
                "Договор на проведение комплексной вневедомственной экспертизы",
                "Кешенді ведомстводан тыс сараптама жүргізу туралы шарт",
                "Договорные документы",
                """
                ═══ ҚАЗАҚ ТІЛІНДЕ ═══

                ШАРТ № {{doc_number}}
                жобалау-сметалық құжаттаманың кешенді ведомстводан тыс сараптамасын жүргізу туралы

                {{region}} қ.                                                        «{{date_formatted}}»

                {{executor_name}}, БСН {{executor_bin}}, аккредиттеу куәлігі № {{executor_accreditation}} ({{executor_accreditation_valid}} дейін жарамды), {{executor_director}} тұлғасында, бұдан әрі «Орындаушы» деп аталады, бір тараптан, және
                {{customer_name}}, {{customer_id_label_kz}} {{customer_iin_bin}} ({{customer_entity_label_kz}}), {{customer_representative}} тұлғасында, бұдан әрі «Тапсырыс беруші» деп аталады, екінші тараптан, бірлесіп «Тараптар» деп аталады, төмендегілер туралы осы Шартты жасасты:

                1. ШАРТТЫҢ ТАҚЫРЫБЫ
                1.1. Тапсырыс беруші тапсырады, ал Орындаушы № {{application_number}} өтінім бойынша «{{object_title}}» объектісіне кешенді ведомстводан тыс сараптама жүргізуге міндеттенеді.
                1.2. Объектінің мекенжайы: {{object_address}}.
                1.3. Жобалау сатысы: {{project_stage}}. Сараптама түрі: {{expertise_type}}.
                1.4. Жобалаушы: {{designer_name}} (БСН: {{designer_bin}}).

                2. ҚЫЗМЕТ ҚҰНЫ ЖӘНЕ ЕСЕП АЙЫРЫСУ ТӘРТІБІ
                2.1. Құрылыс объектісінің сметалық құны {{estimated_cost_formatted}} теңгені құрайды.
                2.2. Осы Шарт бойынша сараптама жүргізу қызметінің құны {{contract_amount_formatted}} теңгені құрайды (есептеуге сәйкес).
                2.3. Төлемді Тапсырыс беруші осы Шартқа қол қойылғаннан кейін Орындаушының есеп айырысу шотына қолма-қол ақшасыз аудару арқылы жүргізеді.

                3. САРАПТАМАНЫ ЖҮРГІЗУ МЕРЗІМІ ЖӘНЕ ТӘРТІБІ
                3.1. Сараптама жүргізу мерзімі осы Шартқа НЦИС-КВЭ жүйесінде ЭЦҚ арқылы екі Тарап қол қойған күннен бастап {{deadline_days}} жұмыс күнін құрайды.
                3.2. Қарау қорытындысы бойынша Орындаушы ЭЦҚ-мен қол қойылатын жиынтық сараптама қорытындысын қалыптастырады және Тапсырыс берушіге орындалған жұмыстар актісін (ОЖА) жібереді.

                4. ТАРАПТАРДЫҢ ДЕРЕКТЕМЕЛЕРІ
                ОРЫНДАУШЫ: {{executor_name}}, БСН {{executor_bin}}, мекенжайы: {{executor_address}}, Банк: {{executor_bank}}, ЖСК: {{executor_iban}}, БСК: {{executor_bik}}.
                ТАПСЫРЫС БЕРУШІ: {{customer_name}}, {{customer_id_label_kz}} {{customer_iin_bin}}, мекенжайы: {{customer_address}}, Банк: {{customer_bank}}, ЖСК: {{customer_iban}}, БСК: {{customer_bik}}.

                ═══ НА РУССКОМ ЯЗЫКЕ ═══

                ДОГОВОР № {{doc_number}}
                на проведение комплексной вневедомственной экспертизы проектно-сметной документации

                г. {{region}}                                                        «{{date_formatted}}»

                {{executor_name}}, БИН {{executor_bin}}, свидетельство об аккредитации № {{executor_accreditation}} (действительно до {{executor_accreditation_valid}}), в лице {{executor_director}}, именуемое в дальнейшем «Исполнитель», с одной стороны, и
                {{customer_name}}, {{customer_id_label}} {{customer_iin_bin}} ({{customer_entity_label}}), в лице {{customer_representative}}, именуемое в дальнейшем «Заказчик», с другой стороны, совместно именуемые «Стороны», заключили настоящий Договор о нижеследующем:

                1. ПРЕДМЕТ ДОГОВОРА
                1.1. Заказчик поручает, а Исполнитель обязуется провести комплексную вневедомственную экспертизу по заявке № {{application_number}} по объекту: «{{object_title}}».
                1.2. Адрес объекта: {{object_address}}.
                1.3. Стадия проектирования: {{project_stage}}. Вид экспертизы: {{expertise_type}}.
                1.4. Проектировщик: {{designer_name}} (БИН: {{designer_bin}}).

                2. СТОИМОСТЬ УСЛУГ И ПОРЯДОК РАСЧЁТОВ
                2.1. Сметная стоимость объекта строительства составляет {{estimated_cost_formatted}} тенге.
                2.2. Стоимость услуг по проведению экспертизы по настоящему Договору составляет {{contract_amount_formatted}} тенге (согласно расчёту).
                2.3. Оплата производится Заказчиком безналичным перечислением на расчётный счёт Исполнителя после подписания настоящего Договора.

                3. СРОКИ И ПОРЯДОК ПРОВЕДЕНИЯ ЭКСПЕРТИЗЫ
                3.1. Срок проведения экспертизы составляет {{deadline_days}} рабочих дней с даты подписания настоящего Договора обеими Сторонами посредством ЭЦП в системе НЦИС-КВЭ.
                3.2. По результатам рассмотрения Исполнитель формирует сводное Экспертное заключение, подписываемое ЭЦП, и направляет Заказчику Акт выполненных работ (АВР).

                4. РЕКВИЗИТЫ СТОРОН
                ИСПОЛНИТЕЛЬ: {{executor_name}}, БИН {{executor_bin}}, адрес: {{executor_address}}, Банк: {{executor_bank}}, ИИК: {{executor_iban}}, БИК: {{executor_bik}}.
                ЗАКАЗЧИК: {{customer_name}}, {{customer_id_label}} {{customer_iin_bin}}, адрес: {{customer_address}}, Банк: {{customer_bank}}, ИИК: {{customer_iban}}, БИК: {{customer_bik}}.
                """
        ));
        DEFAULT_TEMPLATES.put("avr", new TemplateDef(
                "Акт выполненных работ (АВР) между Заказчиком и Исполнителем",
                "Орындалған жұмыстар актісі (ОЖА)",
                "Закрывающие документы",
                """
                АКТ ВЫПОЛНЕННЫХ РАБОТ (ОКАЗАННЫХ УСЛУГ) № {{doc_number}}
                к Договору № {{contract_number}} по заявке № {{application_number}}

                г. {{region}}                                                        «{{date_formatted}}»

                Исполнитель: {{executor_name}} (БИН {{executor_bin}})
                Заказчик: {{customer_name}} ({{customer_id_label}} {{customer_iin_bin}})

                Настоящим Актом Стороны подтверждают, что Исполнитель в полном объёме и в установленные сроки выполнил работы по проведению комплексной вневедомственной экспертизы по объекту:
                «{{object_title}}» (адрес: {{object_address}}).

                1. Индивидуальный номер заявки: {{application_number}}
                2. Номер экспертного заключения: {{conclusion_number}}
                3. Наименование оказанных услуг: {{expertise_type}} (стадия: {{project_stage}})
                4. Количество рассмотренных документов ПСД: {{documents_count}} ед., закрытых замечаний: {{remarks_closed_count}} из {{remarks_total_count}}.
                5. Итоговая стоимость выполненных работ: {{contract_amount_formatted}} тенге.

                Выполненные работы соответствуют условиям Договора и требованиям законодательства Республики Казахстан. Заказчик претензий по объёму, качеству и срокам оказания услуг не имеет.

                Настоящий Акт составлен в электронном виде в системе НЦИС-КВЭ и имеет равную юридическую силу после подписания ЭЦП обеих Сторон.
                """
        ));
        DEFAULT_TEMPLATES.put("conclusion", new TemplateDef(
                "Экспертное заключение комплексной вневедомственной экспертизы",
                "Кешенді ведомстводан тыс сараптаманың сараптамалық қорытындысы",
                "Экспертные документы",
                """
                ЭКСПЕРТНОЕ ЗАКЛЮЧЕНИЕ № {{doc_number}}
                комплексной вневедомственной экспертизы по заявке № {{application_number}}

                г. {{region}}                                                        «{{date_formatted}}»

                Экспертная организация: {{executor_name}} (БИН {{executor_bin}}, аккредитация № {{executor_accreditation}})
                Наименование объекта: «{{object_title}}»
                Местоположение: {{object_address}}
                Заказчик: {{customer_name}} ({{customer_id_label}} {{customer_iin_bin}})
                Проектировщик: {{designer_name}} (БИН {{designer_bin}})
                Стадия проектирования: {{project_stage}}
                Вид экспертизы: {{expertise_type}}
                Сметная стоимость объекта: {{estimated_cost_formatted}} тенге

                1. СОСТАВ ЭКСПЕРТНОЙ ГРУППЫ И РАССМОТРЕННЫЕ РАЗДЕЛЫ
                {{experts_summary}}

                2. РЕЗУЛЬТАТЫ РАССМОТРЕНИЯ И ОТРАБОТКИ ЗАМЕЧАНИЙ
                Всего представлено материалов: {{documents_count}} файл(ов).
                Сформировано замечаний: {{remarks_total_count}}, из них закрыто/принято: {{remarks_closed_count}}.

                3. ВЫВОДЫ
                Представленная проектно-сметная документация по объекту «{{object_title}}» соответствует требованиям государственных нормативов в области архитектуры, градостроительства и строительства Республики Казахстан.
                РЕШЕНИЕ: РЕКОМЕНДОВАТЬ К УТВЕРЖДЕНИЮ (ПОЛОЖИТЕЛЬНОЕ ЗАКЛЮЧЕНИЕ).

                Настоящее заключение подписано средствами ЭЦП в соответствии с Законом РК «Об электронном документе и электронной цифровой подписи» и подлежит передаче в государственный Портал (ID дела: {{system_uuid}}).
                """
        ));
        DEFAULT_TEMPLATES.put("notice_accept", new TemplateDef(
                "Уведомление о принятии заявки и проверке комплектности",
                "Өтінімді қабылдау және жиынтықтылығын тексеру туралы хабарлама",
                "Уведомления",
                """
                УВЕДОМЛЕНИЕ № {{doc_number}}
                о принятии заявки № {{application_number}} в работу

                Дата формирования: {{date_formatted}}

                Уважаемый(ая) {{customer_name}} ({{customer_id_label}} {{customer_iin_bin}}),
                сообщаем, что Ваша заявка № {{application_number}} по объекту «{{object_title}}» прошла проверку комплектности в экспертной организации {{executor_name}} (БИН {{executor_bin}}).

                Статус проверки комплектности: ПРИНЯТО.
                Загружено документов: {{documents_count}}.
                Следующий этап: Подписание договора на проведение экспертизы посредством ЭЦП.
                """
        ));
        DEFAULT_TEMPLATES.put("notice_return", new TemplateDef(
                "Уведомление о возврате заявки на доукомплектование",
                "Өтінімді толықтыруға қайтару туралы хабарлама",
                "Уведомления",
                """
                УВЕДОМЛЕНИЕ № {{doc_number}}
                о возврате заявки № {{application_number}} на доукомплектование

                Дата формирования: {{date_formatted}}

                Уважаемый(ая) {{customer_name}} ({{customer_id_label}} {{customer_iin_bin}}),
                по результатам проверки комплектности пакета документов по заявке № {{application_number}} («{{object_title}}») выявлена необходимость доукомплектования.

                Причина возврата / комментарий: {{completeness_comment}}
                Просим загрузить недостающие документы в личном кабинете НЦИС-КВЭ и повторно направить заявку на проверку.
                """
        ));
    }

    private static final Pattern PLACEHOLDER_RE = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*}}");
    private static final DateTimeFormatter DD_MM_YYYY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final Map<String, String> PREFIX_MAP = Map.of(
            "contract", "ДОГ",
            "avr", "АВР",
            "conclusion", "ЭЗ",
            "notice_accept", "УВД-П",
            "notice_return", "УВД-В",
            "remarks_summary", "СЛЗ"
    );

    private final DatabaseService db;

    public DocGenService(DatabaseService db) {
        this.db = db;
    }

    public static String formatMoney(double amount) {
        DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.US);
        sym.setGroupingSeparator(' ');
        sym.setDecimalSeparator('.');
        DecimalFormat df = new DecimalFormat("#,##0.00", sym);
        return df.format(amount);
    }

    public static String computeTextSha256(String text) {
        return computeBytesSha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String computeBytesSha256(byte[] raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(raw));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String renderTemplateText(String templateStr, Map<String, Object> context) {
        Matcher m = PLACEHOLDER_RE.matcher(templateStr);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1).trim();
            Object val = context.get(key);
            String replacement = (val != null && !String.valueOf(val).isEmpty()) ? String.valueOf(val) : "—";
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public Map<String, Object> buildApplicationContext(Connection conn, long applicationId, String docNumber) throws SQLException {
        Map<String, Object> a = db.queryOne(
                conn,
                """
                SELECT a.*,
                       c.entity_type AS c_entity_type, c.name AS c_name, c.iin_bin AS c_iin_bin,
                       c.director_name AS c_director, c.address AS c_address, c.bank_name AS c_bank,
                       c.iban AS c_iban, c.bik AS c_bik,
                       e.name AS e_name, e.bin AS e_bin, e.accreditation_no AS e_accred,
                       e.accreditation_valid_until AS e_accred_valid, e.director_name AS e_director,
                       e.address AS e_address, e.bank_name AS e_bank, e.iban AS e_iban, e.bik AS e_bik
                FROM applications a
                JOIN customers c ON c.id = a.customer_id
                JOIN executors e ON e.id = a.executor_id
                WHERE a.id = ?
                """,
                applicationId
        );
        if (a == null) {
            throw new IllegalArgumentException("Заявка не найдена");
        }

        long docsCount = db.queryLong(conn, "SELECT COUNT(*) FROM application_documents WHERE application_id = ?", applicationId);
        long remarksTotal = db.queryLong(conn, "SELECT COUNT(*) FROM remarks WHERE application_id = ?", applicationId);
        long remarksClosed = db.queryLong(conn, "SELECT COUNT(*) FROM remarks WHERE application_id = ? AND status IN ('accepted', 'closed')", applicationId);

        Map<String, Object> contractRow = db.queryOne(
                conn,
                "SELECT doc_number FROM generated_documents WHERE application_id = ? AND doc_kind = 'contract' ORDER BY id DESC LIMIT 1",
                applicationId
        );
        Map<String, Object> conclusionRow = db.queryOne(
                conn,
                "SELECT doc_number FROM generated_documents WHERE application_id = ? AND doc_kind = 'conclusion' ORDER BY id DESC LIMIT 1",
                applicationId
        );

        List<Map<String, Object>> experts = db.queryList(
                conn,
                """
                SELECT ea.section_code, ea.section_name, u.full_name, u.attestation_no
                FROM expert_assignments ea
                JOIN users u ON u.id = ea.expert_id
                WHERE ea.application_id = ?
                ORDER BY ea.id
                """,
                applicationId
        );

        String expertsSummary;
        if (!experts.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < experts.size(); i++) {
                Map<String, Object> ex = experts.get(i);
                if (i > 0) sb.append("\n");
                String att = str(ex.get("attestation_no"));
                sb.append("- Раздел ").append(str(ex.get("section_code")))
                        .append(" (").append(str(ex.get("section_name"))).append("): ")
                        .append(str(ex.get("full_name")))
                        .append(" (аттестат: ").append(att.isEmpty() ? "действующий" : att).append(")");
            }
            expertsSummary = sb.toString();
        } else {
            expertsSummary = "- Экспертная группа назначена в рамках аккредитованной организации.";
        }

        boolean isLegal = "legal".equals(str(a.get("c_entity_type")));
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("doc_number", docNumber);
        ctx.put("date_formatted", LocalDate.now().format(DD_MM_YYYY));
        ctx.put("application_number", str(a.get("application_number")));
        ctx.put("system_uuid", str(a.get("system_uuid")));
        ctx.put("object_title", str(a.get("title")));
        ctx.put("object_address", str(a.get("object_address")));
        ctx.put("region", str(a.get("region")));
        ctx.put("project_stage", str(a.get("project_stage")));
        ctx.put("expertise_type", str(a.get("expertise_type")));
        ctx.put("designer_name", nonEmpty(str(a.get("designer_name")), "Не указан"));
        ctx.put("designer_bin", nonEmpty(str(a.get("designer_bin")), "—"));
        ctx.put("estimated_cost_formatted", formatMoney(asDouble(a.get("estimated_cost"))));
        ctx.put("contract_amount_formatted", formatMoney(asDouble(a.get("contract_amount"))));
        ctx.put("deadline_days", asInt(a.get("deadline_days")));
        ctx.put("completeness_comment", nonEmpty(str(a.get("completeness_comment")), "Необходимо приложить недостающие обязательные разделы."));
        ctx.put("executor_name", str(a.get("e_name")));
        ctx.put("executor_bin", str(a.get("e_bin")));
        ctx.put("executor_accreditation", str(a.get("e_accred")));
        ctx.put("executor_accreditation_valid", str(a.get("e_accred_valid")));
        ctx.put("executor_director", str(a.get("e_director")));
        ctx.put("executor_address", nonEmpty(str(a.get("e_address")), str(a.get("region"))));
        ctx.put("executor_bank", nonEmpty(str(a.get("e_bank")), "АО «Народный Банк Казахстана»"));
        ctx.put("executor_iban", nonEmpty(str(a.get("e_iban")), "—"));
        ctx.put("executor_bik", nonEmpty(str(a.get("e_bik")), "HSBKKZKX"));
        ctx.put("customer_name", str(a.get("c_name")));
        ctx.put("customer_iin_bin", str(a.get("c_iin_bin")));
        ctx.put("customer_id_label", isLegal ? "БИН" : "ИИН");
        ctx.put("customer_entity_label", isLegal ? "Юридическое лицо" : "Физическое лицо");
        ctx.put("customer_id_label_kz", isLegal ? "БСН" : "ЖСН");
        ctx.put("customer_entity_label_kz", isLegal ? "Заңды тұлға" : "Жеке тұлға");
        String cDir = str(a.get("c_director"));
        ctx.put("customer_representative", (isLegal && !cDir.isEmpty()) ? cDir : str(a.get("c_name")));
        ctx.put("customer_address", nonEmpty(str(a.get("c_address")), str(a.get("region"))));
        ctx.put("customer_bank", nonEmpty(str(a.get("c_bank")), "—"));
        ctx.put("customer_iban", nonEmpty(str(a.get("c_iban")), "—"));
        ctx.put("customer_bik", nonEmpty(str(a.get("c_bik")), "—"));
        ctx.put("documents_count", docsCount);
        ctx.put("remarks_total_count", remarksTotal);
        ctx.put("remarks_closed_count", remarksClosed);
        ctx.put("contract_number", contractRow != null ? str(contractRow.get("doc_number")) : "б/н");
        ctx.put("conclusion_number", conclusionRow != null ? str(conclusionRow.get("doc_number")) : "подготавливается");
        ctx.put("experts_summary", expertsSummary);
        return ctx;
    }

    private static String nonEmpty(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    public Path writeDocxDocument(
            Path outputPath,
            String title,
            String docNumber,
            String applicationNumber,
            String renderedText,
            String sha256Hash,
            List<Map<String, Object>> signatures
    ) {
        try {
            if (outputPath.getParent() != null) {
                Files.createDirectories(outputPath.getParent());
            }
            try (XWPFDocument doc = new XWPFDocument()) {
                XWPFParagraph headerP = doc.createParagraph();
                headerP.setAlignment(ParagraphAlignment.RIGHT);
                XWPFRun runH = headerP.createRun();
                runH.setFontFamily("Calibri");
                runH.setFontSize(9);
                runH.setColor("475569");
                runH.setText("НЦИС-КВЭ | Заявка № " + applicationNumber + " | Документ № " + docNumber);

                XWPFParagraph titleP = doc.createParagraph();
                titleP.setAlignment(ParagraphAlignment.CENTER);
                XWPFRun runT = titleP.createRun();
                runT.setFontFamily("Calibri");
                runT.setBold(true);
                runT.setFontSize(14);
                runT.setColor("0F2942");
                runT.setText(title);

                for (String line : renderedText.split("\\r?\\n", -1)) {
                    XWPFParagraph p = doc.createParagraph();
                    p.setSpacingAfter(80);
                    XWPFRun r = p.createRun();
                    r.setFontFamily("Calibri");
                    r.setFontSize(11);
                    r.setText(line);
                }

                doc.createParagraph();

                XWPFParagraph sigHeading = doc.createParagraph();
                XWPFRun rSh = sigHeading.createRun();
                rSh.setFontFamily("Calibri");
                rSh.setBold(true);
                rSh.setFontSize(11);
                rSh.setColor("0F2942");
                rSh.setText("СВЕДЕНИЯ ОБ ЭЛЕКТРОННЫХ ЦИФРОВЫХ ПОДПИСЯХ (ЭЦП)");

                if (signatures != null && !signatures.isEmpty()) {
                    XWPFTable table = doc.createTable(1, 4);
                    XWPFTableRow hdr = table.getRow(0);
                    hdr.getCell(0).setText("Сторона");
                    hdr.getCell(1).setText("Подписант / ИИН (БИН)");
                    hdr.getCell(2).setText("Сертификат ЭЦП");
                    hdr.getCell(3).setText("Дата и время (UTC)");

                    for (Map<String, Object> s : signatures) {
                        XWPFTableRow row = table.createRow();
                        String partyRole = str(s.get("party_role"));
                        String roleLabel = switch (partyRole) {
                            case "executor" -> "Исполнитель";
                            case "customer" -> "Заказчик";
                            case "signer" -> "Подписант / Экспертная организация";
                            default -> partyRole;
                        };
                        row.getCell(0).setText(roleLabel);

                        String bin = str(s.get("signer_bin"));
                        String orgPart = !bin.isEmpty() ? "\n" + str(s.get("signer_org")) + " (БИН " + bin + ")" : "";
                        row.getCell(1).setText(str(s.get("signer_name")) + "\nИИН: " + str(s.get("signer_iin")) + orgPart);
                        row.getCell(2).setText("№ " + str(s.get("cert_serial")) + "\n" + str(s.get("cert_issuer")));
                        row.getCell(3).setText(str(s.get("signed_at")));
                    }
                } else {
                    XWPFParagraph pUns = doc.createParagraph();
                    XWPFRun rUns = pUns.createRun();
                    rUns.setFontFamily("Calibri");
                    rUns.setItalic(true);
                    rUns.setText("Документ сформирован автоматически. Ожидает подписания ЭЦП в системе НЦИС-КВЭ.");
                }

                XWPFParagraph footerP = doc.createParagraph();
                footerP.setSpacingBefore(240);
                XWPFRun rf = footerP.createRun();
                rf.setFontFamily("Calibri");
                rf.setFontSize(9);
                rf.setColor("64748B");
                rf.setText("Контрольная сумма SHA-256 содержимого: " + sha256Hash);

                try (OutputStream os = Files.newOutputStream(outputPath)) {
                    doc.write(os);
                }
            }
            return outputPath;
        } catch (Exception e) {
            throw new RuntimeException("Ошибка формирования файла .docx: " + e.getMessage(), e);
        }
    }

    public Map<String, Object> generateDocumentForApplication(
            Connection conn,
            long applicationId,
            String docKind,
            Long createdBy,
            String customBody
    ) throws SQLException {
        Map<String, Object> appRow = db.queryOne(conn, "SELECT application_number FROM applications WHERE id = ?", applicationId);
        if (appRow == null) {
            throw new IllegalArgumentException("Заявка не найдена");
        }
        String appNum = str(appRow.get("application_number"));

        Map<String, Object> tplRow = db.queryOne(conn, "SELECT * FROM document_templates WHERE code = ?", docKind);
        String title;
        String templateStr;
        boolean staleContract = "contract".equals(docKind) && tplRow != null && !str(tplRow.get("body_template")).contains("ШАРТ №");
        if ("contract".equals(docKind) && (tplRow == null || staleContract)) {
            TemplateDef td = DEFAULT_TEMPLATES.get("contract");
            title = td.nameKz() + " / " + td.nameRu();
            templateStr = td.bodyTemplate();
        } else if (tplRow != null) {
            title = str(tplRow.get("name_ru"));
            templateStr = str(tplRow.get("body_template"));
        } else if (DEFAULT_TEMPLATES.containsKey(docKind)) {
            TemplateDef td = DEFAULT_TEMPLATES.get(docKind);
            title = td.nameRu();
            templateStr = td.bodyTemplate();
        } else {
            throw new IllegalArgumentException("Неизвестный тип шаблона: " + docKind);
        }

        long maxV = db.queryLong(
                conn,
                "SELECT COALESCE(MAX(version), 0) FROM generated_documents WHERE application_id = ? AND doc_kind = ?",
                applicationId, docKind
        );
        int version = (int) maxV + 1;

        String shortNum = appNum.replace("КВЭ-", "");
        String docNumber = PREFIX_MAP.getOrDefault(docKind, "ДОК") + "-" + shortNum + "-v" + version;

        String renderedText;
        if (customBody != null && !customBody.isBlank()) {
            renderedText = customBody;
        } else {
            Map<String, Object> ctx = buildApplicationContext(conn, applicationId, docNumber);
            renderedText = renderTemplateText(templateStr, ctx);
        }

        String sha256Hash = computeTextSha256(renderedText);
        String filename = docKind + "_" + applicationId + "_v" + version + ".docx";
        Path docxPath = db.getGeneratedDir().resolve(filename);

        writeDocxDocument(docxPath, title, docNumber, appNum, renderedText, sha256Hash, List.of());

        db.update(
                conn,
                "UPDATE generated_documents SET status = 'superseded' WHERE application_id = ? AND doc_kind = ? AND is_locked = 0",
                applicationId, docKind
        );

        long docId = db.insert(
                conn,
                """
                INSERT INTO generated_documents (
                    application_id, doc_kind, doc_number, title, version, rendered_text,
                    docx_path, sha256_hash, status, executor_signed, customer_signed, is_locked, created_by, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'draft', 0, 0, 0, ?, ?)
                """,
                applicationId,
                docKind,
                docNumber,
                title,
                version,
                renderedText,
                docxPath.toString(),
                sha256Hash,
                createdBy,
                DatabaseService.utcNow()
        );

        return db.queryOne(conn, "SELECT * FROM generated_documents WHERE id = ?", docId);
    }
}
