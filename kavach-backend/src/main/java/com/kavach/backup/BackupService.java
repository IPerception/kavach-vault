package com.kavach.backup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    static final int KEEP = 5;
    private static final Pattern BACKUP_NAME = Pattern.compile("^kavach-backup-(\\d{8}-\\d{6})(?:-(\\d+))?\\.db$");
    private static final Pattern STALE_PART = Pattern.compile("^kavach-backup-.*\\.db\\.part$");

    private final DataSource dataSource;
    private final Path dataDir;
    private final Path destFile;

    @Autowired
    public BackupService(DataSource dataSource) {
        this(dataSource, Path.of(System.getProperty("kavach.data.dir",
                System.getProperty("user.home") + "/.kavach")));
    }

    BackupService(DataSource dataSource, Path dataDir) {
        this.dataSource = dataSource;
        this.dataDir = dataDir;
        this.destFile = dataDir.resolve("backup-destination.txt");
    }

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void runStartupBackup() {
        if (!Files.exists(destFile)) {
            return;
        }
        try {
            String dest = Files.readString(destFile).strip();
            if (!dest.isBlank()) {
                backup(Path.of(dest));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Startup backup skipped: {}", e.getMessage());
        }
    }

    public String getDestination() throws IOException {
        if (!Files.exists(destFile)) {
            return null;
        }
        String value = Files.readString(destFile).strip();
        return value.isBlank() ? null : value;
    }

    public void setDestination(String destination) throws IOException {
        if (destination == null || destination.isBlank()) {
            Files.deleteIfExists(destFile);
            return;
        }
        Path dest = Path.of(destination);
        if (!Files.isDirectory(dest)) {
            throw new IllegalArgumentException("Destination must be an existing directory: " + destination);
        }
        Files.writeString(destFile, destination);
    }

    public void clearDestination() throws IOException {
        Files.deleteIfExists(destFile);
    }

    public String runNow() throws IOException {
        String dest = getDestination();
        if (dest == null) {
            throw new IllegalStateException("No backup destination configured.");
        }
        Path destPath = Path.of(dest);
        String filename = backup(destPath);
        return destPath.resolve(filename).toString();
    }

    /**
     * Writes a consistent snapshot of the live database into destDir and keeps the newest
     * {@value #KEEP} backups there. VACUUM INTO reads through WAL, so un-checkpointed rows are
     * included. The snapshot is written to a .part file and renamed only when complete, so a
     * crash never leaves a truncated file that looks like a backup. Synchronized so the startup
     * run and "Back up now" cannot interleave.
     */
    synchronized String backup(Path destDir) throws IOException {
        if (!Files.isDirectory(destDir)) {
            throw new IllegalArgumentException("Backup destination is not a directory: " + destDir);
        }
        deleteStaleParts(destDir);

        String stamp = LocalDateTime.now().format(TIMESTAMP);
        String filename = "kavach-backup-" + stamp + ".db";
        for (int n = 2; Files.exists(destDir.resolve(filename)); n++) {
            filename = "kavach-backup-" + stamp + "-" + n + ".db";
        }
        Path part = destDir.resolve(filename + ".part");
        try {
            vacuumInto(part);
            // Document mirror (planned) slots in here, before the snapshot is finalized.
            Files.move(part, destDir.resolve(filename), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(part);
            throw e;
        }
        prune(destDir);
        log.info("Backup written to {}/{}", destDir, filename);
        return filename;
    }

    private void vacuumInto(Path target) throws IOException {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("VACUUM INTO ?")) {
            ps.setString(1, target.toAbsolutePath().toString());
            ps.execute();
        } catch (SQLException e) {
            throw new IOException("Database backup failed: " + e.getMessage(), e);
        }
    }

    private void deleteStaleParts(Path destDir) throws IOException {
        try (Stream<Path> files = Files.list(destDir)) {
            for (Path p : files.filter(f -> STALE_PART.matcher(f.getFileName().toString()).matches()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /** Deletes all but the newest KEEP backups. Files not matching the backup name pattern are never touched. */
    private void prune(Path destDir) throws IOException {
        List<Path> backups = new ArrayList<>();
        try (Stream<Path> files = Files.list(destDir)) {
            files.filter(f -> BACKUP_NAME.matcher(f.getFileName().toString()).matches()).forEach(backups::add);
        }
        // Newest first: by timestamp, then by same-second sequence (no suffix = 1).
        backups.sort(Comparator.comparing((Path f) -> group(f, 1)).thenComparingInt(f -> seq(f)).reversed());
        for (Path old : backups.stream().skip(KEEP).toList()) {
            try {
                Files.deleteIfExists(old);
            } catch (IOException e) {
                log.warn("Could not delete old backup {}: {}", old, e.getMessage());
            }
        }
    }

    private static String group(Path f, int i) {
        Matcher m = BACKUP_NAME.matcher(f.getFileName().toString());
        return m.matches() ? m.group(i) : "";
    }

    private static int seq(Path f) {
        String g = group(f, 2);
        return g == null || g.isEmpty() ? 1 : Integer.parseInt(g);
    }
}
