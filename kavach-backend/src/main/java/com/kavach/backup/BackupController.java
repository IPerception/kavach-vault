package com.kavach.backup;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/settings/backup")
public class BackupController {

    private final BackupService backupService;

    public BackupController(BackupService backupService) {
        this.backupService = backupService;
    }

    @GetMapping
    public ResponseEntity<Map<String, String>> getDestination() throws IOException {
        String dest = backupService.getDestination();
        Map<String, String> body = new java.util.LinkedHashMap<>();
        body.put("destination", dest != null ? dest : "");
        // Where backups really go: the destination plus the profile subfolder, if any.
        if (dest != null) {
            body.put("folder", backupService.effectiveFolder(java.nio.file.Path.of(dest)).toString());
        }
        // Local time of the newest kavach-backup-*.db there, for the Settings status line.
        backupService.lastBackupTime().ifPresent(t -> body.put("lastBackupAt", t.toString()));
        return ResponseEntity.ok(body);
    }

    @PutMapping
    public ResponseEntity<?> setDestination(@RequestBody Map<String, String> body) throws IOException {
        String destination = body.get("destination");
        try {
            backupService.setDestination(destination);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("detail", e.getMessage()));
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> clearDestination() throws IOException {
        backupService.clearDestination();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/run")
    public ResponseEntity<Map<String, Object>> runNow() throws IOException {
        try {
            BackupService.BackupResult result = backupService.runNow();
            return ResponseEntity.ok(Map.of(
                    "path", result.file().toString(),
                    "documentsCopied", result.documentsCopied(),
                    "documentsMissing", result.documentsMissing()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("detail", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("detail", e.getMessage()));
        }
    }
}
