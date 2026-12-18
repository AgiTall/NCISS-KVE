package kz.nciskve.controller;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

@RestController
public class WebController {

    @GetMapping("/api/health")
    public Map<String, Object> healthCheck() {
        return Map.of(
                "status", "ok",
                "system", "НЦИС-КВЭ",
                "version", "1.0.0",
                "runtime", "Java " + Runtime.version()
        );
    }

    @GetMapping("/")
    public ResponseEntity<?> serveIndex() {
        Path indexPath = Path.of("static", "index.html").toAbsolutePath().normalize();
        if (Files.exists(indexPath)) {
            Resource res = new FileSystemResource(indexPath);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/html; charset=UTF-8"))
                    .body(res);
        }
        return ResponseEntity.ok(Map.of("message", "НЦИС-КВЭ API работает. Поместите index.html в папку static/."));
    }
}
