package kz.nciskve.service;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static kz.nciskve.service.DatabaseService.str;

/** Генерация PDF (казахский и русский текст, кириллица с ә ғ қ ң ө ұ ү һ і). */
@Service
public class PdfService {

    private static final String[][] FONT_CANDIDATES = {
            {"static/fonts/regular.ttf", "static/fonts/bold.ttf"},
            {"C:/Windows/Fonts/times.ttf", "C:/Windows/Fonts/timesbd.ttf"},
            {"/usr/share/fonts/truetype/liberation/LiberationSerif-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSerif-Bold.ttf"},
            {"/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf"},
    };

    private BaseFont load(int idx) throws Exception {
        for (String[] c : FONT_CANDIDATES) {
            if (Files.exists(Path.of(c[idx]))) {
                return BaseFont.createFont(c[idx], BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
            }
        }
        throw new IllegalStateException("Не найден шрифт с кириллицей. Положите TTF в static/fonts/regular.ttf и bold.ttf");
    }

    public byte[] render(String title, String docNumber, String applicationNumber, String text,
                         String sha256, List<Map<String, Object>> signatures) {
        try {
            BaseFont reg = load(0);
            BaseFont bold = load(1);
            Font fBody = new Font(reg, 11);
            Font fSmall = new Font(reg, 8.5f, Font.NORMAL, new Color(80, 80, 80));
            Font fTitle = new Font(bold, 13);
            Font fHead = new Font(bold, 11);
            Font fMark = new Font(bold, 10, Font.NORMAL, new Color(60, 60, 60));

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document doc = new Document(PageSize.A4, 62, 42, 50, 50);
            PdfWriter.getInstance(doc, out);
            doc.open();

            Paragraph head = new Paragraph("НЦИС-КВЭ · Өтінім / Заявка № " + applicationNumber
                    + " · Құжат / Документ № " + docNumber, fSmall);
            head.setAlignment(Element.ALIGN_RIGHT);
            head.setSpacingAfter(10);
            doc.add(head);

            for (String line : text.split("\\r?\\n", -1)) {
                String t = line.stripTrailing();
                if (t.isBlank()) {
                    doc.add(new Paragraph(" ", new Font(reg, 5)));
                    continue;
                }
                Paragraph p;
                if (t.startsWith("═══")) {
                    p = new Paragraph(t.replace("═", "").trim().toUpperCase(), fMark);
                    p.setAlignment(Element.ALIGN_CENTER);
                    p.setSpacingBefore(8);
                    p.setSpacingAfter(6);
                } else if (t.matches("^(ШАРТ|ДОГОВОР)\\s*№.*")) {
                    p = new Paragraph(t, fTitle);
                    p.setAlignment(Element.ALIGN_CENTER);
                } else if (t.matches("^\\d+\\.\\s+\\p{Lu}[\\p{Lu}\\s,.ЖӘҒҚҢӨҰҮҺІ]+$")) {
                    p = new Paragraph(t, fHead);
                    p.setSpacingBefore(6);
                } else {
                    p = new Paragraph(t, fBody);
                    p.setAlignment(Element.ALIGN_JUSTIFIED);
                }
                p.setSpacingAfter(2);
                doc.add(p);
            }

            Paragraph sh = new Paragraph("ЭЦП / ЭЦҚ — ЭЛЕКТРОНДЫҚ ЦИФРЛЫҚ ҚОЛТАҢБА / ЭЛЕКТРОННАЯ ЦИФРОВАЯ ПОДПИСЬ", fHead);
            sh.setSpacingBefore(18);
            sh.setSpacingAfter(6);
            doc.add(sh);

            if (signatures != null && !signatures.isEmpty()) {
                PdfPTable table = new PdfPTable(new float[]{1.2f, 2.6f, 2.4f, 1.6f});
                table.setWidthPercentage(100);
                for (String h : new String[]{"Тарап / Сторона", "Қол қоюшы / Подписант", "Сертификат", "Күні / Дата (UTC)"}) {
                    PdfPCell c = new PdfPCell(new Phrase(h, new Font(bold, 8.5f)));
                    c.setBackgroundColor(new Color(235, 235, 230));
                    c.setPadding(4);
                    table.addCell(c);
                }
                for (Map<String, Object> s : signatures) {
                    String role = switch (str(s.get("party_role"))) {
                        case "executor" -> "Орындаушы / Исполнитель";
                        case "customer" -> "Тапсырыс беруші / Заказчик";
                        default -> "Қол қоюшы / Подписант";
                    };
                    String bin = str(s.get("signer_bin"));
                    String who = str(s.get("signer_name")) + "\nИИН: " + str(s.get("signer_iin"))
                            + (bin.isEmpty() ? "" : "\n" + str(s.get("signer_org")) + " (БИН " + bin + ")");
                    String cert = "№ " + str(s.get("cert_serial")) + "\n" + str(s.get("cert_issuer"));
                    for (String v : new String[]{role, who, cert, str(s.get("signed_at"))}) {
                        PdfPCell c = new PdfPCell(new Phrase(v, new Font(reg, 8.5f)));
                        c.setPadding(4);
                        table.addCell(c);
                    }
                }
                doc.add(table);
            } else {
                doc.add(new Paragraph("Құжат ЭЦҚ-мен қол қоюды күтуде. / Документ ожидает подписания ЭЦП.", fSmall));
            }

            Paragraph foot = new Paragraph("SHA-256: " + sha256, new Font(reg, 7.5f, Font.NORMAL, new Color(100, 100, 100)));
            foot.setSpacingBefore(12);
            doc.add(foot);
            doc.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Ошибка формирования PDF: " + e.getMessage(), e);
        }
    }
}
