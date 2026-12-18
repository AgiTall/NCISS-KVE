package kz.nciskve;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.nciskve.service.DatabaseService;
import kz.nciskve.service.DocGenService;
import kz.nciskve.service.EcpService;
import kz.nciskve.service.SeedService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class NcisKveApiTest {

    private static Path tempDb;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws Exception {
        tempDb = Files.createTempDirectory("ncis_kve_test_").resolve("test_ncis_kve.db");
        registry.add("ncis.db-path", () -> tempDb.toString());
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(MvcResult res) throws Exception {
        return mapper.readValue(res.getResponse().getContentAsString(StandardCharsets.UTF_8), new TypeReference<>() {});
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> loginByRole(String role, String entityType, int executorIdx) throws Exception {
        MvcResult keysRes = mvc.perform(get("/api/auth/demo-keys")).andExpect(status().isOk()).andReturn();
        List<Map<String, Object>> keys = (List<Map<String, Object>>) readMap(keysRes).get("keys");
        List<Map<String, Object>> matches = keys.stream()
                .filter(k -> role.equals(k.get("role")) && (entityType == null || entityType.equals(k.get("entity_type"))))
                .toList();
        assertFalse(matches.isEmpty(), "No demo key found for role=" + role);
        Map<String, Object> target = matches.get(executorIdx);

        MvcResult resp = mvc.perform(post("/api/auth/login-demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("user_id", target.get("id"), "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return readMap(resp);
    }

    private String bearer(Map<String, Object> session) {
        return "Bearer " + session.get("token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEcpP12LoginAndInspectIndividualAndLegal() throws Exception {
        MvcResult keysRes = mvc.perform(get("/api/auth/demo-keys")).andExpect(status().isOk()).andReturn();
        List<Map<String, Object>> keys = (List<Map<String, Object>>) readMap(keysRes).get("keys");
        Map<String, Object> flKey = keys.stream().filter(k -> "individual".equals(k.get("entity_type"))).findFirst().orElseThrow();
        Map<String, Object> ulKey = keys.stream().filter(k -> "legal".equals(k.get("entity_type")) && "customer".equals(k.get("role"))).findFirst().orElseThrow();

        for (Map<String, Object> key : List.of(flKey, ulKey)) {
            MvcResult dl = mvc.perform(get("/api/auth/demo-keys/" + key.get("id") + "/download"))
                    .andExpect(status().isOk())
                    .andReturn();
            byte[] p12Bytes = dl.getResponse().getContentAsByteArray();
            assertTrue(p12Bytes.length > 500);

            MockMultipartFile p12File = new MockMultipartFile("file", "key.p12", "application/x-pkcs12", p12Bytes);

            // Inspect certificate without logging in
            MvcResult inspectOk = mvc.perform(multipart("/api/auth/inspect-p12")
                            .file(p12File)
                            .param("password", "123456"))
                    .andExpect(status().isOk())
                    .andReturn();
            Map<String, Object> info = readMap(inspectOk);
            assertEquals(key.get("entity_type"), info.get("entity_type"));
            assertNotNull(info.get("cert_serial"));

            // Wrong password rejected
            mvc.perform(multipart("/api/auth/login-p12")
                            .file(p12File)
                            .param("password", "wrong_password"))
                    .andExpect(status().isUnauthorized());

            // Valid password logs in with X.509 verification
            MvcResult ok = mvc.perform(multipart("/api/auth/login-p12")
                            .file(p12File)
                            .param("password", "123456"))
                    .andExpect(status().isOk())
                    .andReturn();
            Map<String, Object> data = readMap(ok);
            Map<String, Object> user = (Map<String, Object>) data.get("user");
            Map<String, Object> cert = (Map<String, Object>) data.get("certificate");
            assertEquals(key.get("entity_type"), user.get("entity_type"));
            assertNotNull(cert.get("serial"));
        }
    }

    @Test
    void testSeparateDatabasesCustomersAndExecutors() throws Exception {
        Map<String, Object> admin = loginByRole("sys_admin", null, 0);
        String auth = bearer(admin);

        Map<String, Object> custs = readMap(mvc.perform(get("/api/customers").header("Authorization", auth)).andExpect(status().isOk()).andReturn());
        Map<String, Object> execs = readMap(mvc.perform(get("/api/executors").header("Authorization", auth)).andExpect(status().isOk()).andReturn());
        assertTrue(((Number) custs.get("total")).intValue() >= 4);
        assertTrue(((Number) execs.get("total")).intValue() >= 2);

        mvc.perform(post("/api/customers")
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "entity_type", "individual",
                                "name", "Тестовый Заказчик ФЛ",
                                "iin_bin", "910203300555",
                                "region", "г. Караганда"
                        ))))
                .andExpect(status().isOk());

        mvc.perform(post("/api/executors")
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "name", "ТОО «КарагандаЭксперт»",
                                "bin", "210440099888",
                                "accreditation_no", "АКК-РК-00999",
                                "director_name", "Садыков Ермек",
                                "director_iin", "790512300888",
                                "region", "г. Караганда"
                        ))))
                .andExpect(status().isOk());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testConfigurableDocumentTypes() throws Exception {
        Map<String, Object> admin = loginByRole("sys_admin", null, 0);
        String auth = bearer(admin);

        mvc.perform(post("/api/document-types")
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "code", "MANSUR_SPEC_DOC",
                                "name_ru", "Специальное заключение по техусловиям (добавлено Мансуром)",
                                "name_kz", "Техникалық шарттар бойынша арнайы қорытынды",
                                "is_required", true,
                                "allowed_formats", "pdf,docx"
                        ))))
                .andExpect(status().isOk());

        Map<String, Object> all = readMap(mvc.perform(get("/api/document-types").header("Authorization", auth)).andExpect(status().isOk()).andReturn());
        List<Map<String, Object>> items = (List<Map<String, Object>>) all.get("items");
        assertTrue(items.stream().anyMatch(d -> "MANSUR_SPEC_DOC".equals(d.get("code"))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFullWorkflowAndDocumentAutomation() throws Exception {
        Map<String, Object> custUl = loginByRole("customer", "legal", 0);
        Map<String, Object> exec1Signer = loginByRole("signer", null, 0);
        Map<String, Object> exec1Expert = loginByRole("expert", null, 0);
        Map<String, Object> exec2Signer = loginByRole("signer", null, 1);

        Object exec1Id = ((Map<String, Object>) exec1Signer.get("user")).get("executor_id");
        Object exec1ExpertUserId = ((Map<String, Object>) exec1Expert.get("user")).get("id");

        // 1. Создание заявки
        Map<String, Object> createResp = readMap(mvc.perform(post("/api/applications")
                        .header("Authorization", bearer(custUl))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "title", "Тестовый ЖК «Байтерек»",
                                "object_address", "г. Астана, ул. Достык, 10",
                                "designer_name", "ТОО «КонфликтПроект»",
                                "designer_bin", "990140000999",
                                "estimated_cost", 1000000000,
                                "contract_amount", 2500000,
                                "executor_id", exec1Id
                        ))))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> appObj = (Map<String, Object>) createResp.get("application");
        long appId = ((Number) appObj.get("id")).longValue();
        String appNum = (String) appObj.get("application_number");
        assertTrue(appNum.startsWith("КВЭ-"));
        assertEquals("application", appObj.get("status"));

        // Изоляция данных
        mvc.perform(get("/api/applications/" + appId).header("Authorization", bearer(exec2Signer)))
                .andExpect(status().isForbidden());

        // 2. Загрузка документа ПСД
        MockMultipartFile pdfFile = new MockMultipartFile("file", "proekt_ar.pdf", "application/pdf", "%PDF-1.4 test content".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> upResp = readMap(mvc.perform(multipart("/api/applications/" + appId + "/documents")
                        .file(pdfFile)
                        .param("doc_type_id", "4")
                        .param("notes", "Первая редакция АР")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> docObj = (Map<String, Object>) upResp.get("document");
        assertEquals(1, ((Number) docObj.get("version")).intValue());
        assertEquals(64, ((String) docObj.get("sha256_hash")).length());

        // 3. Принятие комплектности -> автогенерация Договора
        Map<String, Object> compResp = readMap(mvc.perform(post("/api/applications/" + appId + "/completeness")
                        .header("Authorization", bearer(exec1Signer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("decision", "approve", "comment", "Комплект принят"))))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("contract_signing", compResp.get("status"));
        long contractId = ((Number) ((Map<String, Object>) compResp.get("contract")).get("id")).longValue();

        // Проверка скачивания реального .docx
        byte[] docxBytes = mvc.perform(get("/api/generated-documents/" + contractId + "/download")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertTrue(docxBytes.length > 100);
        assertEquals('P', (char) docxBytes[0]);
        assertEquals('K', (char) docxBytes[1]);

        // 4. Двустороннее подписание Договора ЭЦП
        Map<String, Object> s1 = readMap(mvc.perform(multipart("/api/applications/" + appId + "/generated-documents/" + contractId + "/sign")
                        .param("password", "123456")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("executor_signed", ((Map<String, Object>) s1.get("document")).get("status"));

        Map<String, Object> s2 = readMap(mvc.perform(multipart("/api/applications/" + appId + "/generated-documents/" + contractId + "/sign")
                        .param("password", "123456")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("fully_signed", ((Map<String, Object>) s2.get("document")).get("status"));
        assertEquals("in_progress", s2.get("application_status"));

        // Реальная криптографическая проверка подписей
        Map<String, Object> v = readMap(mvc.perform(get("/api/applications/" + appId + "/generated-documents/" + contractId + "/verify")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(true, v.get("content_intact"));
        List<Map<String, Object>> sigs = (List<Map<String, Object>>) v.get("signatures");
        assertEquals(2, sigs.size());
        assertTrue(sigs.stream().allMatch(s -> Boolean.TRUE.equals(s.get("valid"))));

        // 5. Конфликт интересов
        mvc.perform(post("/api/applications/" + appId + "/experts")
                        .header("Authorization", bearer(exec1Signer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "expert_id", exec1ExpertUserId,
                                "section_code", "АР",
                                "section_name", "Архитектурные решения"
                        ))))
                .andExpect(status().isConflict());

        // 6. Замечание -> блокировка заключения -> ответ -> закрытие
        Map<String, Object> rem = readMap(mvc.perform(post("/api/applications/" + appId + "/remarks")
                        .header("Authorization", bearer(exec1Expert))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "section_name", "АР",
                                "normative_basis", "СН РК 3.02-01",
                                "summary", "Уточнить отметку уровня чистого пола."
                        ))))
                .andExpect(status().isOk())
                .andReturn());
        long remId = ((Number) ((Map<String, Object>) rem.get("remark")).get("id")).longValue();

        mvc.perform(post("/api/applications/" + appId + "/generate-document")
                        .header("Authorization", bearer(exec1Signer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("doc_kind", "conclusion"))))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/applications/" + appId + "/remarks/" + remId + "/respond")
                        .header("Authorization", bearer(custUl))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("message", "Отметка уточнена на листе АР-02."))))
                .andExpect(status().isOk());

        mvc.perform(post("/api/applications/" + appId + "/remarks/" + remId + "/status")
                        .header("Authorization", bearer(exec1Expert))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("status", "closed", "message", "Принято и закрыто"))))
                .andExpect(status().isOk());

        // 7. Заключение -> подписание -> автосоздание АВР
        Map<String, Object> conc = readMap(mvc.perform(post("/api/applications/" + appId + "/generate-document")
                        .header("Authorization", bearer(exec1Signer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("doc_kind", "conclusion"))))
                .andExpect(status().isOk())
                .andReturn());
        long concId = ((Number) ((Map<String, Object>) conc.get("document")).get("id")).longValue();

        Map<String, Object> signConc = readMap(mvc.perform(multipart("/api/applications/" + appId + "/generated-documents/" + concId + "/sign")
                        .param("password", "123456")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("avr_signing", signConc.get("application_status"));
        Map<String, Object> avrDoc = (Map<String, Object>) signConc.get("auto_created_avr");
        assertNotNull(avrDoc);
        long avrId = ((Number) avrDoc.get("id")).longValue();

        // 8. Двустороннее подписание АВР -> completed
        Map<String, Object> avrS1 = readMap(mvc.perform(multipart("/api/applications/" + appId + "/generated-documents/" + avrId + "/sign")
                        .param("password", "123456")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("avr_signing", avrS1.get("application_status"));

        Map<String, Object> avrS2 = readMap(mvc.perform(multipart("/api/applications/" + appId + "/generated-documents/" + avrId + "/sign")
                        .param("password", "123456")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("fully_signed", ((Map<String, Object>) avrS2.get("document")).get("status"));
        assertEquals("completed", avrS2.get("application_status"));

        // 9. Поиск
        Map<String, Object> sData = readMap(mvc.perform(get("/api/search")
                        .param("q", appNum)
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> sApps = (List<Map<String, Object>>) sData.get("applications");
        List<Map<String, Object>> sDocs = (List<Map<String, Object>>) sData.get("documents");
        assertTrue(sApps.stream().anyMatch(x -> appNum.equals(x.get("application_number"))));
        assertTrue(sDocs.size() >= 3);

        // 10. Очередь гос. Портала
        Map<String, Object> outboxResp = readMap(mvc.perform(get("/api/portal-outbox")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> outbox = (List<Map<String, Object>>) outboxResp.get("items");
        Map<String, Object> queued = outbox.stream()
                .filter(x -> ((Number) x.get("application_id")).longValue() == appId && "queued".equals(x.get("status")))
                .findFirst().orElseThrow();

        Map<String, Object> disp = readMap(mvc.perform(post("/api/portal-outbox/" + queued.get("id") + "/dispatch")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        String receipt = (String) ((Map<String, Object>) disp.get("item")).get("receipt_number");
        assertTrue(receipt.startsWith("KZ-EPSD-"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testCustomerExecutorChatAndTenantIsolation() throws Exception {
        Map<String, Object> custUl = loginByRole("customer", "legal", 0);
        Map<String, Object> exec1Signer = loginByRole("signer", null, 0);
        Map<String, Object> exec2Signer = loginByRole("signer", null, 1);
        Map<String, Object> auditor = loginByRole("auditor", null, 0);

        // Find an application belonging to custUl + exec1
        Map<String, Object> appsResp = readMap(mvc.perform(get("/api/applications")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> apps = (List<Map<String, Object>>) appsResp.get("items");
        assertFalse(apps.isEmpty());
        long appId = ((Number) apps.get(0).get("id")).longValue();

        // Customer sends a JSON chat message
        Map<String, Object> msg1 = readMap(mvc.perform(post("/api/applications/" + appId + "/chat")
                        .header("Authorization", bearer(custUl))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("body", "Здравствуйте! Когда будет готов договор?"))))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> saved1 = (Map<String, Object>) msg1.get("message");
        assertEquals("customer", saved1.get("sender_side"));

        // Exec1 checks threads -> should see unread_count >= 1
        Map<String, Object> threadsExec1 = readMap(mvc.perform(get("/api/chat/threads")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> thList = (List<Map<String, Object>>) threadsExec1.get("threads");
        Map<String, Object> matchingThread = thList.stream()
                .filter(t -> ((Number) t.get("application_id")).longValue() == appId)
                .findFirst().orElseThrow();
        assertTrue(((Number) matchingThread.get("unread_count")).intValue() >= 1);

        // Exec1 reads chat -> marks read and replies with attachment
        Map<String, Object> chatRead = readMap(mvc.perform(get("/api/applications/" + appId + "/chat")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) chatRead.get("messages");
        assertTrue(msgs.stream().anyMatch(m -> "Здравствуйте! Когда будет готов договор?".equals(m.get("body"))));

        MockMultipartFile attach = new MockMultipartFile("file", "note.txt", "text/plain", "Договор готов".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> msg2 = readMap(mvc.perform(multipart("/api/applications/" + appId + "/chat")
                        .file(attach)
                        .param("body", "Договор уже сформирован, смотрите вложение.")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> saved2 = (Map<String, Object>) msg2.get("message");
        assertEquals("executor", saved2.get("sender_side"));
        assertEquals("note.txt", saved2.get("attachment_name"));
        long msg2Id = ((Number) saved2.get("id")).longValue();

        // Customer downloads attachment
        byte[] dlBytes = mvc.perform(get("/api/applications/" + appId + "/chat/" + msg2Id + "/attachment")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals("Договор готов", new String(dlBytes, StandardCharsets.UTF_8));

        // Photo, Video, and GIF uploads in customer-executor chat (including media-only without text)
        MockMultipartFile photo = new MockMultipartFile("file", "facade.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00});
        Map<String, Object> photoResp = readMap(mvc.perform(multipart("/api/applications/" + appId + "/chat")
                        .file(photo)
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> photoMsg = (Map<String, Object>) photoResp.get("message");
        assertEquals("image", photoMsg.get("attachment_kind"));
        assertEquals("image/jpeg", photoMsg.get("attachment_mime"));
        assertEquals("", photoMsg.get("body"));
        MvcResult inlinePhoto = mvc.perform(get("/api/applications/" + appId + "/chat/" + photoMsg.get("id") + "/attachment")
                        .param("inline", "true")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("image/jpeg", inlinePhoto.getResponse().getContentType());
        assertTrue(inlinePhoto.getResponse().getHeader("Content-Disposition").startsWith("inline"));

        MockMultipartFile video = new MockMultipartFile("file", "site_walk.mp4", "video/mp4", new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p'});
        Map<String, Object> videoResp = readMap(mvc.perform(multipart("/api/applications/" + appId + "/chat")
                        .file(video)
                        .param("body", "Видео осмотра объекта")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> videoMsg = (Map<String, Object>) videoResp.get("message");
        assertEquals("video", videoMsg.get("attachment_kind"));
        assertEquals("video/mp4", videoMsg.get("attachment_mime"));
        MvcResult inlineVideo = mvc.perform(get("/api/applications/" + appId + "/chat/" + videoMsg.get("id") + "/attachment")
                        .param("inline", "true")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("video/mp4", inlineVideo.getResponse().getContentType());

        MockMultipartFile gif = new MockMultipartFile("file", "ok.gif", "image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII));
        Map<String, Object> gifResp = readMap(mvc.perform(multipart("/api/applications/" + appId + "/chat")
                        .file(gif)
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> gifMsg = (Map<String, Object>) gifResp.get("message");
        assertEquals("gif", gifMsg.get("attachment_kind"));
        assertEquals("image/gif", gifMsg.get("attachment_mime"));
        MvcResult inlineGif = mvc.perform(get("/api/applications/" + appId + "/chat/" + gifMsg.get("id") + "/attachment")
                        .param("inline", "true")
                        .header("Authorization", bearer(exec1Signer)))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("image/gif", inlineGif.getResponse().getContentType());

        // Isolation: exec2 cannot read or send messages on exec1's application
        mvc.perform(get("/api/applications/" + appId + "/chat")
                        .header("Authorization", bearer(exec2Signer)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/applications/" + appId + "/chat")
                        .header("Authorization", bearer(exec2Signer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("body", "Чужое сообщение"))))
                .andExpect(status().isForbidden());

        // Auditor is read-only
        mvc.perform(post("/api/applications/" + appId + "/chat")
                        .header("Authorization", bearer(auditor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("body", "Комментарий аудитора"))))
                .andExpect(status().isForbidden());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testTechSupportAccountTicketsAndDiagnostics() throws Exception {
        Map<String, Object> custUl = loginByRole("customer", "legal", 0);
        Map<String, Object> custFl = loginByRole("customer", "individual", 0);
        Map<String, Object> support = loginByRole("tech_support", null, 0);

        // Verify dedicated tech_support account has downloadable .p12 and can log in via .p12
        Map<String, Object> supportUser = (Map<String, Object>) support.get("user");
        assertEquals("tech_support", supportUser.get("role"));
        byte[] supportP12 = mvc.perform(get("/api/auth/demo-keys/" + supportUser.get("id") + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertTrue(supportP12.length > 500);
        mvc.perform(multipart("/api/auth/login-p12")
                        .file(new MockMultipartFile("file", "support.p12", "application/x-pkcs12", supportP12))
                        .param("password", "123456"))
                .andExpect(status().isOk());

        // Tech support cannot create applications (strict separation of roles)
        mvc.perform(post("/api/applications")
                        .header("Authorization", bearer(support))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "title", "Недопустимая заявка",
                                "object_address", "г. Астана",
                                "executor_id", 1,
                                "customer_id", 1
                        ))))
                .andExpect(status().isForbidden());

        // Customer creates a support ticket with screenshot attachment
        MockMultipartFile shot = new MockMultipartFile("file", "error.png", "image/png", "PNGDATA".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> createResp = readMap(mvc.perform(multipart("/api/support/tickets")
                        .file(shot)
                        .param("subject", "Не загружается сертификат ЭЦП")
                        .param("category", "ecp")
                        .param("priority", "high")
                        .param("description", "При входе по ключу выдаёт ошибку 401.")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> ticket = (Map<String, Object>) createResp.get("ticket");
        long ticketId = ((Number) ticket.get("id")).longValue();
        assertTrue(((String) ticket.get("ticket_number")).startsWith("SUP-"));
        assertEquals("open", ticket.get("status"));

        // Another user cannot view custUl's ticket
        mvc.perform(get("/api/support/tickets/" + ticketId)
                        .header("Authorization", bearer(custFl)))
                .andExpect(status().isForbidden());

        // Tech support sees the ticket, takes it into work, adds an internal note and a public reply
        Map<String, Object> listSup = readMap(mvc.perform(get("/api/support/tickets")
                        .header("Authorization", bearer(support)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(true, listSup.get("is_support_agent"));
        List<Map<String, Object>> supItems = (List<Map<String, Object>>) listSup.get("items");
        assertTrue(supItems.stream().anyMatch(x -> ((Number) x.get("id")).longValue() == ticketId));

        Map<String, Object> takeResp = readMap(mvc.perform(post("/api/support/tickets/" + ticketId + "/update")
                        .header("Authorization", bearer(support))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("take", true))))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("in_progress", ((Map<String, Object>) takeResp.get("ticket")).get("status"));

        // Internal technical note (hidden from customer)
        mvc.perform(post("/api/support/tickets/" + ticketId + "/messages")
                        .header("Authorization", bearer(support))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("body", "Внутренний лог: проверен пароль .p12", "is_internal", true))))
                .andExpect(status().isOk());

        // Public reply from tech support with video walkthrough
        MockMultipartFile guideVideo = new MockMultipartFile("file", "ecp_guide.webm", "video/webm", new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3});
        Map<String, Object> supVidResp = readMap(mvc.perform(multipart("/api/support/tickets/" + ticketId + "/messages")
                        .file(guideVideo)
                        .param("body", "Мы перевыпустили тестовый ключ, посмотрите короткую видео-инструкцию.")
                        .param("set_status", "waiting_user")
                        .header("Authorization", bearer(support)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> supVidMsg = (Map<String, Object>) supVidResp.get("message");
        assertEquals("video", supVidMsg.get("attachment_kind"));
        assertEquals("video/webm", supVidMsg.get("attachment_mime"));
        MvcResult inlineSupVid = mvc.perform(get("/api/support/tickets/" + ticketId + "/messages/" + supVidMsg.get("id") + "/attachment")
                        .param("inline", "true")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("video/webm", inlineSupVid.getResponse().getContentType());
        assertTrue(inlineSupVid.getResponse().getHeader("Content-Disposition").startsWith("inline"));

        // Customer replies with a GIF without text
        MockMultipartFile supGif = new MockMultipartFile("file", "thanks.gif", "image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII));
        Map<String, Object> supGifResp = readMap(mvc.perform(multipart("/api/support/tickets/" + ticketId + "/messages")
                        .file(supGif)
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("gif", ((Map<String, Object>) supGifResp.get("message")).get("attachment_kind"));

        // Customer views ticket: sees public reply, must NOT see internal note
        Map<String, Object> custTicketView = readMap(mvc.perform(get("/api/support/tickets/" + ticketId)
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isOk())
                .andReturn());
        List<Map<String, Object>> custMsgs = (List<Map<String, Object>>) custTicketView.get("messages");
        assertTrue(custMsgs.stream().anyMatch(m -> ((String) m.get("body")).contains("перевыпустили тестовый ключ")));
        assertTrue(custMsgs.stream().noneMatch(m -> ((String) m.get("body")).contains("Внутренний лог")));

        // Tech support resolves ticket with summary
        Map<String, Object> resResp = readMap(mvc.perform(post("/api/support/tickets/" + ticketId + "/update")
                        .header("Authorization", bearer(support))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("status", "resolved", "resolution_summary", "Ключ .p12 перевыпущен и проверен"))))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("resolved", ((Map<String, Object>) resResp.get("ticket")).get("status"));

        // Technical diagnostics: forbidden for customer, allowed for tech_support
        mvc.perform(get("/api/support/diagnostics")
                        .header("Authorization", bearer(custUl)))
                .andExpect(status().isForbidden());

        Map<String, Object> diag = readMap(mvc.perform(get("/api/support/diagnostics")
                        .header("Authorization", bearer(support)))
                .andExpect(status().isOk())
                .andReturn());
        Map<String, Object> health = (Map<String, Object>) diag.get("health");
        assertEquals(true, health.get("storage_ok"));
        assertTrue(((List<?>) diag.get("users")).size() >= 10);

        // Notifications summary works for both users and tech_support
        Map<String, Object> notif = readMap(mvc.perform(get("/api/notifications/summary")
                        .header("Authorization", bearer(support)))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(true, notif.get("is_support_agent"));
        assertNotNull(notif.get("open_support_tickets"));
    }

    @Test
    void testLegacyUsersTableMigrationPreservesDataAndAddsTechSupport() throws Exception {
        Path legacyDb = Files.createTempDirectory("ncis_legacy_").resolve("legacy.db");
        DatabaseService legacyDbSvc = new DatabaseService(legacyDb.toString());

        // Create legacy schema without 'tech_support' in CHECK constraint
        try (var conn = legacyDbSvc.getConnection(); var st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE executors (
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
                    """);
            st.execute("""
                    CREATE TABLE customers (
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
                    """);
            st.execute("""
                    CREATE TABLE users (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        full_name TEXT NOT NULL,
                        iin TEXT NOT NULL,
                        entity_type TEXT NOT NULL CHECK(entity_type IN ('individual', 'legal')),
                        org_name TEXT DEFAULT '',
                        org_bin TEXT DEFAULT '',
                        position TEXT DEFAULT '',
                        role TEXT NOT NULL CHECK(role IN (
                            'sys_admin', 'org_admin', 'group_lead', 'expert', 'signer', 'customer', 'auditor'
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
            st.execute("INSERT INTO executors (name, bin, accreditation_no, accreditation_valid_until, director_name, director_iin, created_at) VALUES ('ТОО Старый', '111111111111', 'АКК-1', '2029-01-01', 'Иванов', '800101300111', '2026-01-01T00:00:00Z')");
            st.execute("INSERT INTO users (full_name, iin, entity_type, role, executor_id, created_at) VALUES ('Старый Пользователь', '800101300111', 'legal', 'signer', 1, '2026-01-01T00:00:00Z')");
        }

        SeedService seedSvc = new SeedService(legacyDbSvc, new DocGenService(legacyDbSvc), new EcpService(), mapper);
        seedSvc.seedIfEmpty();

        legacyDbSvc.inTransactionVoid(conn -> {
            long oldUser = legacyDbSvc.queryLong(conn, "SELECT COUNT(*) FROM users WHERE full_name = 'Старый Пользователь'");
            long supportUsers = legacyDbSvc.queryLong(conn, "SELECT COUNT(*) FROM users WHERE role = 'tech_support'");
            assertEquals(1L, oldUser);
            assertEquals(1L, supportUsers);
        });
    }
}
