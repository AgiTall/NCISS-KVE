package kz.nciskve;

import kz.nciskve.service.DocGenService;
import kz.nciskve.service.PdfService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BilingualContractPdfTest {

    @Test
    void contractIsKazakhFirstThenRussianAndRendersToPdf() {
        String tpl = DocGenService.DEFAULT_TEMPLATES.get("contract").bodyTemplate();
        assertTrue(tpl.indexOf("ШАРТ №") >= 0 && tpl.indexOf("ШАРТ №") < tpl.indexOf("ДОГОВОР №"));

        byte[] pdf = new PdfService().render("Шарт / Договор", "ДОГ-1", "КВЭ-1", tpl.replaceAll("\\{\\{[^}]+}}", "x"), "abc", List.of(
                Map.<String, Object>of("party_role", "executor", "signer_name", "Әлім Ұлы", "signer_iin", "1", "cert_serial", "2", "signed_at", "now")));
        assertEquals("%PDF", new String(pdf, 0, 4));
        assertTrue(pdf.length > 5000);
    }
}
