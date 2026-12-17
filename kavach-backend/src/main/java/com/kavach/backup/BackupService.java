package com.kavach.backup;

import com.kavach.auth.AuthService;
import com.kavach.credential.ItemTextConvertedEvent;
import com.kavach.document.DocumentFileStore;
import com.kavach.repository.DocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.TreeSet;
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
    private static final Pattern STALE_MIRROR_PART = Pattern.compile("^[0-9a-f]{32}\\.kvdoc\\.part$");

    /** Folder inside the backup destination holding the additive copy of the .kvdoc files. */
    public static final String MIRROR_DIR = "kavach-documents";

    /** Names the vault a backup folder belongs to; guards against mixing two vaults' backups. */
    public static final String OWNER_MARKER = "kavach-vault-id.txt";

    static final String FOREIGN_FOLDER_MESSAGE = "This folder holds another Kavach vault's backups "
            + "(for example from a vault that was reset). Choose a different folder.";

    /** The outcome of one backup: the finished snapshot and how many document files were copied / missing live. */
    public record BackupResult(Path file, int documentsCopied, int documentsMissing) {}

    private final DataSource dataSource;
    private final DocumentFileStore documentFileStore;
    private final BackupDatabaseReader databaseReader;
    private final DocumentRepository documentRepository;
    private final Path dataDir;
    private final Path destFile;
    private final String profile;
    private final Supplier<Optional<String>> vaultId;
    // True when the startup backup was held back until the first unlock converted item text.
    private final AtomicBoolean startupBackupPostponed = new AtomicBoolean();

    /**
     * The data dir comes from the Spring property (main() sets it as a system property in the
     * app), so @SpringBootTest contexts use application-test.properties and never read the
     * developer's real ~/.kavach/backup-destination.txt -- a startup backup from a test run
     * would otherwise write into the real destination and rotate real backups out.
     */
    @Autowired
    public BackupService(DataSource dataSource,
                         @Value("${kavach.data.dir:${user.home}/.kavach}") String dataDir,
                         @Value("${kavach.profile:}") String profile,
                         DocumentFileStore documentFileStore,
                         BackupDatabaseReader databaseReader, DocumentRepository documentRepository,
                         AuthService authService) {
        this(dataSource, Path.of(dataDir), profile, documentFileStore, databaseReader, documentRepository,
                authService::vaultId);
    }

    BackupService(DataSource dataSource, Path dataDir, DocumentFileStore documentFileStore,
                  BackupDatabaseReader databaseReader, DocumentRepository documentRepository) {
        this(dataSource, dataDir, "", documentFileStore, databaseReader, documentRepository, Optional::empty);
    }

    BackupService(DataSource dataSource, Path dataDir, String profile, DocumentFileStore documentFileStore,
                  BackupDatabaseReader databaseReader, DocumentRepository documentRepository,
                  Supplier<Optional<String>> vaultId) {
        this.dataSource = dataSource;
        this.documentFileStore = documentFileStore;
        this.databaseReader = databaseReader;
        this.documentRepository = documentRepository;
        this.dataDir = dataDir;
        this.destFile = dataDir.resolve("backup-destination.txt");
        this.profile = profile == null ? "" : profile.strip();
        this.vaultId = vaultId;
    }

    public static Path mirrorDir(Path destDir) {
        return destDir.resolve(MIRROR_DIR);
    }

    /**
     * The folder backups really go into: the chosen destination, plus a subfolder named after the
     * profile when one is set (so profiles sharing a destination never prune each other's backups).
     */
    public Path effectiveFolder(Path chosenDestination) {
        return profile.isEmpty() ? chosenDestination : chosenDestination.resolve(profile);
    }

    /**
     * Refuses a folder whose owner marker names another vault. An absent marker, a missing
     * folder, or a vault that has no id yet passes. Never deletes or writes anything.
     */
    private void checkOwner(Path folder) throws IOException {
        Optional<String> id = vaultId.get();
        Path marker = folder.resolve(OWNER_MARKER);
        if (id.isEmpty() || !Files.isRegularFile(marker)) {
            return;
        }
        if (!Files.readString(marker).strip().equals(id.get())) {
            throw new IllegalArgumentException(FOREIGN_FOLDER_MESSAGE);
        }
    }

    private void claimFolder(Path folder) throws IOException {
        Optional<String> id = vaultId.get();
        Path marker = folder.resolve(OWNER_MARKER);
        if (id.isPresent() && !Files.exists(marker)) {
            Files.writeString(marker, id.get());
        }
    }

    /**
     * Backs up at startup, unless item text is still held in plain form (see
     * {@link #plainItemTextWaiting()}): the snapshot would copy it, and nothing can convert it
     * before the vault is unlocked. The backup is then postponed to the next unlock, which
     * always follows a conversion attempt (see {@link #onItemTextConverted()}).
     */
    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void runStartupBackup() {
        if (!Files.exists(destFile)) {
            return;
        }
        if (plainItemTextWaiting()) {
            startupBackupPostponed.set(true);
            log.info("Startup backup postponed until the vault is unlocked");
            return;
        }
        runConfiguredBackup("Startup backup skipped");
    }

    /**
     * Runs the startup backup that runStartupBackup postponed. Published by ItemTextConversion
     * at every unlock that had held rows, after it converted them and scrubbed. Does nothing
     * when no backup was postponed in this process.
     */
    @Async
    @EventListener(ItemTextConvertedEvent.class)
    public void onItemTextConverted() {
        if (startupBackupPostponed.compareAndSet(true, false)) {
            if (!runConfiguredBackup("Postponed startup backup skipped")) {
                startupBackupPostponed.set(true); // try again at the next unlock
            }
        }
    }

    /** Whether a startup backup is being held until the next unlock (for tests and diagnostics). */
    public boolean isStartupBackupPostponed() {
        return startupBackupPostponed.get();
    }

    /** @return false when it failed; a missing or blank destination counts as nothing to do */
    private boolean runConfiguredBackup(String failurePrefix) {
        try {
            String dest = getDestination();
            if (dest != null) {
                backup(Path.of(dest));
            }
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("{}: {}", failurePrefix, e.getMessage());
            return false;
        }
    }

    /**
     * Whether a snapshot taken now would copy plain item text: credential_plain holds rows AND
     * no unlock has finished the conversion yet (vault_user.plaintext_scrubbed is false).
     *
     * The second condition keeps a damaged row from stopping backups for good. A row whose key
     * no longer opens stays in credential_plain forever (design decision D3), but the first
     * unlock after the upgrade runs the conversion and then the scrub, which sets the flag, and
     * from then on a backup is allowed even though that row remains. The postponement therefore
     * ends at the first successful unlock at the latest, and it is only ever in force while no
     * unlock has happened since the upgrade. If the scrub keeps failing, the flag stays false
     * and each start postpones again, but every unlock still runs the postponed backup, so a
     * running Kavach is never left without one; "Back up now" is not gated at all.
     *
     * If the database cannot be asked, the answer is yes: backing up later is safe, copying
     * plain text is not. A database without credential_plain (not yet upgraded, or a test
     * database) has nothing held.
     */
    public boolean plainItemTextWaiting() {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            try (ResultSet table = st.executeQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'credential_plain'")) {
                if (!table.next()) {
                    return false;
                }
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT EXISTS (SELECT 1 FROM credential_plain) "
                            + "AND EXISTS (SELECT 1 FROM vault_user WHERE plaintext_scrubbed = 0)")) {
                return rs.next() && rs.getInt(1) == 1;
            }
        } catch (SQLException e) {
            log.warn("Could not check for plain item text, treating it as present: {}", e.getMessage());
            return true;
        }
    }

    public String getDestination() throws IOException {
        if (!Files.exists(destFile)) {
            return null;
        }
        String value = Files.readString(destFile).strip();
        return value.isBlank() ? null : value;
    }

    /**
     * When the newest backup in the destination was taken, from its file name
     * (kavach-backup-yyyyMMdd-HHmmss[-n].db, the same names retention keeps). Empty when the
     * destination is unset, missing or holds no backup yet. Never throws: this only feeds the
     * Settings status line.
     */
    public java.util.Optional<LocalDateTime> lastBackupTime() {
        try {
            String dest = getDestination();
            Path folder = dest == null ? null : effectiveFolder(Path.of(dest));
            if (folder == null || !Files.isDirectory(folder)) {
                return java.util.Optional.empty();
            }
            try (Stream<Path> files = Files.list(folder)) {
                return files.map(f -> BACKUP_NAME.matcher(f.getFileName().toString()))
                        .filter(Matcher::matches)
                        .map(m -> m.group(1))
                        .max(Comparator.naturalOrder())
                        .map(stamp -> LocalDateTime.parse(stamp, TIMESTAMP));
            }
        } catch (IOException | RuntimeException e) {
            log.debug("Could not read the last backup time: {}", e.getMessage());
            return java.util.Optional.empty();
        }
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
        checkOwner(effectiveFolder(dest));
        Files.writeString(destFile, destination);
    }

    public void clearDestination() throws IOException {
        Files.deleteIfExists(destFile);
    }

    /**
     * Not gated by plainItemTextWaiting: "Back up now" needs a JWT, so the vault is unlocked,
     * and every unlock converts held item text (and scrubs) before the session starts. Rows
     * still held now can only be damaged-key rows, which stay plain by owner decision (D3), so
     * copying them is no new exposure.
     */
    public BackupResult runNow() throws IOException {
        String dest = getDestination();
        if (dest == null) {
            throw new IllegalStateException("No backup destination configured.");
        }
        return backup(Path.of(dest));
    }

    /**
     * Writes a consistent snapshot of the live database into the effective folder under
     * chosenDir (chosenDir itself, or its profile subfolder), mirrors the document
     * files it references into destDir/kavach-documents, and keeps the newest {@value #KEEP}
     * backups there. VACUUM INTO reads through WAL, so un-checkpointed rows are included. The
     * snapshot is written to a .part file and renamed only when complete - and only after its
     * documents are mirrored - so a backup that exists always has its files beside it. A crash
     * never leaves a truncated file that looks like a backup. Synchronized so the startup
     * run and "Back up now" cannot interleave.
     */
    synchronized BackupResult backup(Path chosenDir) throws IOException {
        if (!Files.isDirectory(chosenDir)) {
            throw new IllegalArgumentException("Backup destination is not a directory: " + chosenDir);
        }
        Path destDir = effectiveFolder(chosenDir);
        checkOwner(destDir);
        Files.createDirectories(destDir);
        Path mirror = mirrorDir(destDir);
        deleteStaleParts(destDir, STALE_PART);
        if (Files.isDirectory(mirror)) {
            deleteStaleParts(mirror, STALE_MIRROR_PART);
        }

        String stamp = LocalDateTime.now().format(TIMESTAMP);
        String filename = "kavach-backup-" + stamp + ".db";
        for (int n = 2; Files.exists(destDir.resolve(filename)); n++) {
            filename = "kavach-backup-" + stamp + "-" + n + ".db";
        }
        Path part = destDir.resolve(filename + ".part");
        int copied = 0;
        int missing = 0;
        try {
            vacuumInto(part);
            // Document files the snapshot references, copied before the snapshot is finalized.
            for (String fileId : new TreeSet<>(databaseReader.fileIds(part))) {
                MirrorOutcome outcome = mirrorDocument(fileId, mirror);
                if (outcome == MirrorOutcome.COPIED) {
                    copied++;
                } else if (outcome == MirrorOutcome.LIVE_MISSING) {
                    missing++;
                }
            }
            Files.move(part, destDir.resolve(filename), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(part);
            throw e;
        }
        claimFolder(destDir);
        List<Path> kept = prune(destDir);
        pruneMirror(mirror, kept);
        log.info("Backup written to {}/{} ({} document file(s) copied, {} missing)", destDir, filename, copied, missing);
        return new BackupResult(destDir.resolve(filename), copied, missing);
    }

    private enum MirrorOutcome { COPIED, UP_TO_DATE, LIVE_MISSING }

    /**
     * Copies one live .kvdoc into the mirror unless a same-size copy is already there. Files are
     * immutable once written, so size equality is enough. A live file that is gone keeps whatever
     * copy the mirror already has.
     */
    private MirrorOutcome mirrorDocument(String fileId, Path mirror) throws IOException {
        Path live = documentFileStore.path(fileId);
        if (!Files.isRegularFile(live)) {
            return MirrorOutcome.LIVE_MISSING;
        }
        Path target = mirror.resolve(fileId + DocumentFileStore.EXTENSION);
        if (Files.isRegularFile(target) && Files.size(target) == Files.size(live)) {
            return MirrorOutcome.UP_TO_DATE;
        }
        Files.createDirectories(mirror);
        Path part = mirror.resolve(fileId + DocumentFileStore.EXTENSION + ".part");
        try {
            Files.copy(live, part, StandardCopyOption.REPLACE_EXISTING);
            try (FileChannel channel = FileChannel.open(part, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
            return MirrorOutcome.COPIED;
        } catch (NoSuchFileException e) {
            Files.deleteIfExists(part);
            return MirrorOutcome.LIVE_MISSING;
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(part);
            throw e;
        }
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

    private void deleteStaleParts(Path dir, Pattern namePattern) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> namePattern.matcher(f.getFileName().toString()).matches()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /**
     * Deletes mirror files that no kept backup (and no live row) references. If any kept backup
     * cannot be read, nothing is pruned: an unreadable backup might reference any file. Only
     * names matching {@code <32 hex>.kvdoc} are ever considered. Pruning is housekeeping, so a
     * failure here never fails the backup.
     */
    private void pruneMirror(Path mirror, List<Path> keptBackups) {
        if (!Files.isDirectory(mirror)) {
            return;
        }
        try {
            Set<String> referenced = new HashSet<>(documentRepository.findAllFileIds());
            for (Path kept : keptBackups) {
                referenced.addAll(databaseReader.fileIds(kept));
            }
            List<Path> candidates;
            try (Stream<Path> files = Files.list(mirror)) {
                candidates = files.filter(f -> DocumentFileStore.isKvdocName(f.getFileName().toString())).toList();
            }
            for (Path file : candidates) {
                String name = file.getFileName().toString();
                String fileId = name.substring(0, name.length() - DocumentFileStore.EXTENSION.length());
                if (!referenced.contains(fileId)) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Document mirror not pruned: {}", e.getMessage());
        }
    }

    /**
     * Deletes all but the newest KEEP backups and returns the ones that remain (newest first).
     * Files not matching the backup name pattern are never touched.
     */
    private List<Path> prune(Path destDir) throws IOException {
        List<Path> backups = new ArrayList<>();
        try (Stream<Path> files = Files.list(destDir)) {
            files.filter(f -> BACKUP_NAME.matcher(f.getFileName().toString()).matches()).forEach(backups::add);
        }
        // Newest first: by timestamp, then by same-second sequence (no suffix = 1).
        backups.sort(Comparator.comparing((Path f) -> group(f, 1)).thenComparingInt(f -> seq(f)).reversed());
        List<Path> kept = new ArrayList<>(backups.stream().limit(KEEP).toList());
        for (Path old : backups.stream().skip(KEEP).toList()) {
            try {
                Files.deleteIfExists(old);
            } catch (IOException e) {
                // Still on disk, so it still counts as a backup that references documents.
                kept.add(old);
                log.warn("Could not delete old backup {}: {}", old, e.getMessage());
            }
        }
        return kept;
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
