package kz.nciskve.service;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static kz.nciskve.service.DatabaseService.str;

@Service
public class MediaService {

    public static final long MAX_ATTACHMENT_BYTES = 150L * 1024L * 1024L;

    public record MediaInfo(String kind, String mimeType, boolean inlineSafe) {}

    public MediaInfo classify(String filename) {
        if (filename == null || filename.isBlank()) {
            return new MediaInfo("", "application/octet-stream", false);
        }
        String ext = extractExtension(filename);
        return switch (ext) {
            case "gif" -> new MediaInfo("gif", "image/gif", true);
            case "jpg", "jpeg" -> new MediaInfo("image", "image/jpeg", true);
            case "png" -> new MediaInfo("image", "image/png", true);
            case "webp" -> new MediaInfo("image", "image/webp", true);
            case "bmp" -> new MediaInfo("image", "image/bmp", true);
            case "avif" -> new MediaInfo("image", "image/avif", true);
            case "mp4", "m4v" -> new MediaInfo("video", "video/mp4", true);
            case "webm" -> new MediaInfo("video", "video/webm", true);
            case "mov" -> new MediaInfo("video", "video/quicktime", true);
            case "ogv", "ogg" -> new MediaInfo("video", "video/ogg", true);
            case "avi" -> new MediaInfo("video", "video/x-msvideo", false);
            case "mkv" -> new MediaInfo("video", "video/x-matroska", false);
            case "pdf" -> new MediaInfo("file", "application/pdf", false);
            case "txt", "log" -> new MediaInfo("file", "text/plain; charset=utf-8", false);
            default -> new MediaInfo("file", "application/octet-stream", false);
        };
    }

    public String extractExtension(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot >= filename.length() - 1) return "";
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    public void enrichMessageMedia(Map<String, Object> msg) {
        if (msg == null) return;
        String name = str(msg.get("attachment_name"));
        if (name.isEmpty()) {
            msg.put("attachment_kind", "");
            msg.put("attachment_mime", "");
            return;
        }
        MediaInfo info = classify(name);
        msg.put("attachment_kind", info.kind());
        msg.put("attachment_mime", info.mimeType());
    }

    public ResponseEntity<Resource> buildFileResponse(Path storedPath, String originalName, boolean inlineRequested) {
        MediaInfo info = classify(originalName);
        boolean serveInline = inlineRequested && info.inlineSafe();

        HttpHeaders headers = new HttpHeaders();
        ContentDisposition disposition = serveInline
                ? ContentDisposition.inline().filename(originalName, StandardCharsets.UTF_8).build()
                : ContentDisposition.attachment().filename(originalName, StandardCharsets.UTF_8).build();
        headers.setContentDisposition(disposition);
        headers.set("X-Content-Type-Options", "nosniff");

        MediaType mediaType = serveInline
                ? MediaType.parseMediaType(info.mimeType())
                : MediaType.APPLICATION_OCTET_STREAM;

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .headers(headers)
                .contentType(mediaType);

        if (serveInline) {
            builder.cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate());
        }
        return builder.body(new FileSystemResource(storedPath));
    }
}
