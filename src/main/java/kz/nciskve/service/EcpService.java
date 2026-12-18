package kz.nciskve.service;

import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.springframework.stereotype.Service;

import javax.security.auth.x500.X500Principal;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECKey;
import java.security.interfaces.RSAKey;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Модуль работы с ЭЦП (Электронная цифровая подпись РК — НУЦ РК / PKCS#12 .p12/.pfx).
 * Поддерживает реальные ключи RSA, ECDSA и ГОСТ (через BouncyCastle).
 */
@Service
public class EcpService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(ZoneOffset.UTC);

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    public record ParsedCertificate(
            PrivateKey privateKey,
            X509Certificate certificate,
            String fullName,
            String iin,
            String entityType,
            String orgName,
            String orgBin,
            String certSerial,
            String certIssuer,
            String validFrom,
            String validTo,
            String keyAlgo,
            String email,
            String subjectRfc4514
    ) {
        public Map<String, Object> toPublicInfoMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("full_name", fullName);
            m.put("iin", iin);
            m.put("entity_type", entityType);
            m.put("org_name", orgName);
            m.put("org_bin", orgBin);
            m.put("cert_serial", certSerial);
            m.put("cert_issuer", certIssuer);
            m.put("valid_from", validFrom);
            m.put("valid_to", validTo);
            m.put("key_algo", keyAlgo);
            m.put("subject_rfc4514", subjectRfc4514);
            return m;
        }
    }

    public Map<String, String> generateDemoP12(
            Path outputPath,
            String fullName,
            String iin,
            String entityType,
            String orgName,
            String orgBin,
            String password
    ) {
        try {
            if (outputPath.getParent() != null) {
                Files.createDirectories(outputPath.getParent());
            }

            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME);
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();

            X500NameBuilder subjectBuilder = new X500NameBuilder(BCStyle.INSTANCE);
            subjectBuilder.addRDN(BCStyle.C, "KZ");
            subjectBuilder.addRDN(BCStyle.CN, fullName);
            subjectBuilder.addRDN(BCStyle.SERIALNUMBER, "IIN" + iin);
            if ("legal".equals(entityType) && orgName != null && !orgName.isBlank()) {
                subjectBuilder.addRDN(BCStyle.O, orgName);
                if (orgBin != null && !orgBin.isBlank()) {
                    subjectBuilder.addRDN(BCStyle.OU, "BIN" + orgBin);
                }
            } else {
                subjectBuilder.addRDN(BCStyle.O, "Физическое лицо РК");
            }
            X500Name subject = subjectBuilder.build();

            X500NameBuilder issuerBuilder = new X500NameBuilder(BCStyle.INSTANCE);
            issuerBuilder.addRDN(BCStyle.C, "KZ");
            issuerBuilder.addRDN(BCStyle.O, "НУЦ РК (Тестовый УЦ НЦИС-КВЭ)");
            issuerBuilder.addRDN(BCStyle.CN, "NCA RK TEST CA 2026");
            X500Name issuer = issuerBuilder.build();

            Instant now = Instant.now();
            Instant validFrom = now.minus(5, ChronoUnit.MINUTES);
            Instant validTo = now.plus(365, ChronoUnit.DAYS);
            BigInteger serial = new BigInteger(128, new SecureRandom()).abs();
            if (serial.equals(BigInteger.ZERO)) {
                serial = BigInteger.ONE;
            }

            JcaX509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
                    issuer,
                    serial,
                    Date.from(validFrom),
                    Date.from(validTo),
                    subject,
                    kp.getPublic()
            );

            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(kp.getPrivate());
            X509CertificateHolder holder = certBuilder.build(signer);
            X509Certificate cert = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .getCertificate(holder);

            KeyStore ks = KeyStore.getInstance("PKCS12");
            char[] passChars = (password != null ? password : "123456").toCharArray();
            ks.load(null, null);
            ks.setKeyEntry(fullName, kp.getPrivate(), passChars, new Certificate[]{cert});
            try (OutputStream os = Files.newOutputStream(outputPath)) {
                ks.store(os, passChars);
            }

            Map<String, String> res = new LinkedHashMap<>();
            res.put("serial", serial.toString(16).toUpperCase());
            res.put("issuer", "НУЦ РК (Тестовый УЦ НЦИС-КВЭ)");
            res.put("valid_to", DATE_FMT.format(validTo));
            res.put("path", outputPath.toString());
            return res;
        } catch (Exception e) {
            throw new RuntimeException("Ошибка генерации .p12 сертификата: " + e.getMessage(), e);
        }
    }

    public ParsedCertificate parseP12Certificate(byte[] p12Bytes, String password) {
        if (p12Bytes == null || p12Bytes.length == 0) {
            throw new IllegalArgumentException("Файл ключа ЭЦП пуст");
        }
        char[] passChars = (password != null) ? password.toCharArray() : new char[0];

        KeyStore ks = loadPkcs12(p12Bytes, passChars);

        PrivateKey privateKey = null;
        X509Certificate cert = null;
        boolean gostKeyUnsupported = false;
        try {
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (ks.isKeyEntry(alias)) {
                    var c = ks.getCertificate(alias);
                    try {
                        var key = ks.getKey(alias, passChars);
                        if (key instanceof PrivateKey pk && c instanceof X509Certificate xc) {
                            privateKey = pk;
                            cert = xc;
                            break;
                        }
                    } catch (java.security.UnrecoverableKeyException | java.security.NoSuchAlgorithmException keyEx) {
                        // Казахстанский ГОСТ (1.2.398.*): ключ расшифрован верным паролем, но Java не умеет его
                        // представить. Для входа достаточно сертификата (пароль уже подтверждён расшифровкой).
                        Throwable r = keyEx;
                        while (r.getCause() != null && r.getCause() != r) r = r.getCause();
                        String rl = String.valueOf(r.getMessage()).toLowerCase();
                        if (rl.contains("keyfactory not available") && c instanceof X509Certificate xc) {
                            cert = xc;
                            gostKeyUnsupported = true;
                            break;
                        }
                        throw keyEx;
                    }
                }
            }
        } catch (Exception ex) {
            String m = ex.getMessage() != null ? ex.getMessage() : ex.toString();
            Throwable root = ex;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            String rm = root.getMessage() != null ? root.getMessage() : root.toString();
            String all = (m + " " + rm).toLowerCase();
            String tech = " [" + ex.getClass().getSimpleName() + ": " + m + (root != ex ? " <- " + root.getClass().getSimpleName() + ": " + rm : "") + "]";
            if (all.contains("password") || all.contains("mac invalid") || all.contains("pad block") || all.contains("final block")) {
                if (passChars.length == 0) {
                    throw new IllegalArgumentException("Ключ защищён паролем, а поле «Пароль» пустое. Введите пароль от ЭЦП (его задавали при выпуске ключа)", ex);
                }
                throw new IllegalArgumentException("Неверный пароль закрытого ключа внутри файла" + tech, ex);
            }
            throw new IllegalArgumentException("Контейнер .p12 открылся, но закрытый ключ/сертификат прочитать невозможно: алгоритм ключа не поддерживается "
                    + "(вероятно ГОСТ из НУЦ РК — для таких ключей нужна библиотека KalkanCrypt, а не BouncyCastle/Java). "
                    + "Файл при этом не повреждён, пароль верный" + tech, ex);
        }

        if (cert == null || (privateKey == null && !gostKeyUnsupported)) {
            throw new IllegalArgumentException("Файл ЭЦП не содержит сертификат и закрытый ключ");
        }

        Instant now = Instant.now();
        Instant notBefore = cert.getNotBefore().toInstant();
        Instant notAfter = cert.getNotAfter().toInstant();
        if (notBefore.isAfter(now.plus(10, ChronoUnit.MINUTES))) {
            throw new IllegalArgumentException("Срок действия сертификата ЭЦП ещё не наступил");
        }
        if (notAfter.isBefore(now)) {
            throw new IllegalArgumentException("Срок действия сертификата ЭЦП истёк");
        }

        try {
            X509CertificateHolder holder = new JcaX509CertificateHolder(cert);
            X500Name subj = holder.getSubject();
            X500Name iss = holder.getIssuer();

            String cn = extractAttr(subj, BCStyle.CN);
            String given = extractAttr(subj, BCStyle.GIVENNAME);
            String surname = extractAttr(subj, BCStyle.SURNAME);
            if (cn.isEmpty()) {
                cn = (surname + " " + given).trim();
            } else if (!given.isEmpty() && !cn.toLowerCase().contains(given.toLowerCase())) {
                cn = (cn + " " + given).trim();
            }

            String serialAttr = extractAttr(subj, BCStyle.SERIALNUMBER);
            String orgName = extractAttr(subj, BCStyle.O);
            String ouAttr = extractAttr(subj, BCStyle.OU);
            String email = extractAttr(subj, BCStyle.EmailAddress);

            String iin = serialAttr.replace("IIN", "").trim();
            String orgBin = ouAttr.startsWith("BIN") ? ouAttr.substring(3).trim() : "";

            String entityType = !orgBin.isEmpty() ? "legal" : "individual";
            String issuerO = extractAttr(iss, BCStyle.O);
            String issuerCn = extractAttr(iss, BCStyle.CN);
            String issuerLabel = !issuerO.isEmpty() ? issuerO : (!issuerCn.isEmpty() ? issuerCn : "НУЦ РК");

            return new ParsedCertificate(
                    privateKey,
                    cert,
                    cn,
                    iin,
                    entityType,
                    "legal".equals(entityType) ? orgName : "",
                    orgBin,
                    cert.getSerialNumber().toString(16).toUpperCase(),
                    issuerLabel,
                    DATE_FMT.format(notBefore),
                    DATE_FMT.format(notAfter),
                    privateKey != null ? privateKey.getAlgorithm() : "GOST (НУЦ РК)",
                    email,
                    cert.getSubjectX500Principal().getName(X500Principal.RFC2253)
            );
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Не удалось прочитать реквизиты сертификата X.509: " + ex.getMessage(), ex);
        }
    }

    private KeyStore loadPkcs12(byte[] p12Bytes, char[] passChars) {
        // Сначала пробуем BouncyCastle (поддерживает RSA, ECDSA, ГОСТ НУЦ РК), затем стандартный SunJSSE PKCS12
        Exception lastEx = null;
        Exception firstEx = null;
        char[][] attempts = (passChars.length == 0)
                ? new char[][]{passChars, null}
                : new char[][]{passChars};
        for (char[] pwd : attempts) {
            for (String provider : new String[]{BouncyCastleProvider.PROVIDER_NAME, null}) {
                try {
                    KeyStore ks = (provider != null)
                            ? KeyStore.getInstance("PKCS12", provider)
                            : KeyStore.getInstance("PKCS12");
                    ks.load(new ByteArrayInputStream(p12Bytes), pwd);
                    return ks;
                } catch (Exception ex) {
                    lastEx = ex;
                    if (firstEx == null) firstEx = ex;
                }
            }
        }
        throw diagnoseP12Failure(p12Bytes, passChars, firstEx != null ? firstEx : lastEx);
    }

    private IllegalArgumentException diagnoseP12Failure(byte[] p12Bytes, char[] passChars, Exception lastEx) {
        String raw = lastEx != null && lastEx.getMessage() != null ? lastEx.getMessage() : String.valueOf(lastEx);
        System.err.println("[ECP] Не удалось открыть PKCS#12 (" + p12Bytes.length + " байт, пароль "
                + (passChars.length == 0 ? "пустой" : "указан") + "): "
                + (lastEx != null ? lastEx.getClass().getName() : "?") + ": " + raw);
        String lower = raw.toLowerCase();
        String tech = " [" + (lastEx != null ? lastEx.getClass().getSimpleName() : "?") + ": " + raw + "]";

        // 1. Файл пустой / слишком маленький
        if (p12Bytes == null || p12Bytes.length == 0) {
            return new IllegalArgumentException("Файл пустой (0 байт) — выберите корректный файл .p12/.pfx", lastEx);
        }
        if (p12Bytes.length < 100) {
            return new IllegalArgumentException("Файл слишком маленький (" + p12Bytes.length + " байт) — это не ключ ЭЦП, файл повреждён или выбран не тот" + tech, lastEx);
        }
        // 2. Не DER (PKCS#12 всегда начинается с 0x30)
        if ((p12Bytes[0] & 0xFF) != 0x30) {
            String head = new String(p12Bytes, 0, Math.min(40, p12Bytes.length), java.nio.charset.StandardCharsets.ISO_8859_1).trim();
            String kind = head.startsWith("-----BEGIN") ? "это PEM-файл (текстовый ключ/сертификат), а нужен контейнер .p12/.pfx"
                    : (head.toLowerCase().startsWith("<") ? "это HTML/XML, а не ключ (возможно, скачалась веб-страница)"
                    : (head.startsWith("PK") ? "это ZIP-архив — сначала распакуйте его"
                    : "формат файла не распознан как PKCS#12"));
            return new IllegalArgumentException("Файл НЕ является ключом .p12: " + kind + " (размер " + p12Bytes.length + " байт)", lastEx);
        }
        // 3. Неверный пароль
        boolean wrongPass = lower.contains("password was incorrect") || lower.contains("mac invalid")
                || lower.contains("wrong password") || lower.contains("pad block corrupted")
                || lower.contains("mac verify") || lower.contains("given final block not properly padded");
        if (wrongPass) {
            if (passChars.length == 0) {
                return new IllegalArgumentException("Файл защищён паролем, а пароль не введён — введите пароль от ключа ЭЦП", lastEx);
            }
            return new IllegalArgumentException("Неверный пароль ключа ЭЦП (длина введённого пароля: " + passChars.length
                    + " симв.). Структура файла корректна. Проверьте раскладку, регистр и пробелы в начале/конце" + tech, lastEx);
        }
        // 4. Неподдерживаемое шифрование (напр. ГОСТ)
        if (lower.contains("nosuchalgorithm") || lower.contains("unsupported") || lower.contains("algid")
                || lower.contains("not supported") || lower.contains("unknown") || lower.contains("1.2.398") || lower.contains("1.2.643")) {
            return new IllegalArgumentException("Файл корректный, но использует неподдерживаемый алгоритм шифрования/подписи (возможно, ГОСТ из НУЦ РК)" + tech, lastEx);
        }
        // 5. Повреждение структуры
        return new IllegalArgumentException("Файл ключа повреждён или имеет неверную структуру PKCS#12 (размер " + p12Bytes.length + " байт)" + tech, lastEx);
    }

    private String extractAttr(X500Name name, ASN1ObjectIdentifier oid) {
        if (name == null) return "";
        RDN[] rdns = name.getRDNs(oid);
        if (rdns == null || rdns.length == 0 || rdns[0].getFirst() == null) {
            return "";
        }
        return IETFUtils.valueToString(rdns[0].getFirst().getValue()).trim();
    }

    private String resolveSignatureAlgorithm(String keyAlgo, Object keyObj) {
        String alg = keyAlgo != null ? keyAlgo.toUpperCase() : "";
        if (keyObj instanceof RSAKey || alg.contains("RSA")) {
            return "SHA256withRSA";
        }
        if (alg.contains("GOST3410-2012-512")) {
            return "GOST3411-2012-512withECGOST3410-2012-512";
        }
        if (alg.contains("GOST3410-2012") || alg.contains("ECGOST3410-2012")) {
            return "GOST3411-2012-256withECGOST3410-2012-256";
        }
        if (alg.contains("GOST")) {
            return "GOST3411withECGOST3410";
        }
        if (keyObj instanceof ECKey || alg.contains("EC")) {
            return "SHA256withECDSA";
        }
        throw new IllegalArgumentException("Неподдерживаемый алгоритм ключа ЭЦП: " + keyAlgo);
    }

    public Map<String, String> signHashWithP12(String docSha256, Path p12Path, byte[] p12Bytes, String password) {
        byte[] raw = p12Bytes;
        if ((raw == null || raw.length == 0) && p12Path != null && Files.exists(p12Path)) {
            try {
                raw = Files.readAllBytes(p12Path);
            } catch (Exception e) {
                throw new IllegalArgumentException("Не удалось прочитать файл ключа ЭЦП", e);
            }
        }
        if (raw == null || raw.length == 0) {
            throw new IllegalArgumentException("Файл ключа ЭЦП (.p12/.pfx) не найден: загрузите ключ для подписания");
        }

        ParsedCertificate parsed = parseP12Certificate(raw, password);
        if (parsed.privateKey() == null) {
            throw new IllegalArgumentException("Вход по этому ГОСТ-ключу НУЦ РК работает, но подписать документ им нельзя: "
                    + "для подписи ГОСТ нужна библиотека KalkanCrypt. Используйте RSA-ключ или тестовую ЭЦП");
        }
        try {
            String sigAlg = resolveSignatureAlgorithm(parsed.privateKey().getAlgorithm(), parsed.privateKey());
            Signature signer = Signature.getInstance(sigAlg, BouncyCastleProvider.PROVIDER_NAME);
            signer.initSign(parsed.privateKey());
            signer.update(docSha256.getBytes(StandardCharsets.UTF_8));
            byte[] sigBytes = signer.sign();

            String certBase64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(parsed.certificate().getEncoded());
            String certPem = "-----BEGIN CERTIFICATE-----\n" + certBase64 + "\n-----END CERTIFICATE-----\n";

            Map<String, String> res = new LinkedHashMap<>();
            res.put("signature_hex", HexFormat.of().formatHex(sigBytes));
            res.put("cert_pem", certPem);
            res.put("cert_serial", parsed.certSerial());
            res.put("cert_issuer", parsed.certIssuer());
            res.put("signer_name", parsed.fullName());
            res.put("signer_iin", parsed.iin());
            res.put("signer_org", parsed.orgName());
            res.put("signer_bin", parsed.orgBin());
            return res;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Ошибка криптографического подписания: " + ex.getMessage(), ex);
        }
    }

    public Map<String, Object> verifySignature(String docSha256, String signatureHex, String certPem) {
        Map<String, Object> res = new LinkedHashMap<>();
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509", BouncyCastleProvider.PROVIDER_NAME);
            X509Certificate cert = (X509Certificate) cf.generateCertificate(
                    new ByteArrayInputStream(certPem.getBytes(StandardCharsets.US_ASCII))
            );
            PublicKey pub = cert.getPublicKey();
            String sigAlg = resolveSignatureAlgorithm(pub.getAlgorithm(), pub);

            byte[] data = docSha256.getBytes(StandardCharsets.UTF_8);
            byte[] sigBytes = HexFormat.of().parseHex(signatureHex);

            Signature verifier = Signature.getInstance(sigAlg, BouncyCastleProvider.PROVIDER_NAME);
            verifier.initVerify(pub);
            verifier.update(data);
            boolean ok = verifier.verify(sigBytes);

            if (!ok) {
                res.put("valid", false);
                res.put("reason", "Подпись не соответствует документу (документ изменён или подпись подделана)");
                return res;
            }

            res.put("valid", true);
            res.put("reason", "Подпись математически верна (" + sigAlg + ")");
            res.put("cert_not_before", DATE_FMT.format(cert.getNotBefore().toInstant()));
            res.put("cert_not_after", DATE_FMT.format(cert.getNotAfter().toInstant()));
            res.put("cert_subject", cert.getSubjectX500Principal().getName(X500Principal.RFC2253));
            res.put("cert_issuer", cert.getIssuerX500Principal().getName(X500Principal.RFC2253));
            return res;
        } catch (Exception ex) {
            res.put("valid", false);
            res.put("reason", "Не удалось разобрать подпись/сертификат: " + ex.getMessage());
            return res;
        }
    }
}
