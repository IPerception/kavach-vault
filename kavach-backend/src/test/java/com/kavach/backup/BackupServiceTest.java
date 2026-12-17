package com.kavach.backup;

import com.kavach.credential.ItemTextConvertedEvent;
import com.kavach.document.DocumentFileStore;
import com.kavach.repository.DocumentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BackupServiceTest {

    @TempDir
    Path tmp;

    Path dataDir;
    Path dest;
    SQLiteDataSource ds;
    BackupService service;
    DocumentRepository documentRepository;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = Files.createDirectory(tmp.resolve("data"));
        dest = Files.createDirectory(tmp.resolve("dest"));
        ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dataDir.resolve("kavach.db"));
        documentRepository = mock(DocumentRepository.class);
        service = new BackupService(ds, dataDir, new DocumentFileStore(dataDir), new BackupDatabaseReader(), documentRepository);
    }

    private List<String> destFiles() throws Exception {
        try (Stream<Path> s = Files.list(dest)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void lastBackupTimeIsTheNewestBackupNameAndIgnoresOtherFiles() throws Exception {
        assertThat(service.lastBackupTime()).isEmpty(); // no destination yet

        service.setDestination(dest.toString());
        assertThat(service.lastBackupTime()).isEmpty(); // destination holds no backup yet

        Files.writeString(dest.resolve("kavach-backup-20261201-090000.db"), "x");
        Files.writeString(dest.resolve("kavach-backup-20261203-180500-2.db"), "x");
        Files.writeString(dest.resolve("kavach-backup-20261202-120000.db"), "x");
        Files.writeString(dest.resolve("kavach-backup-20991231-235959.db.part"), "x"); // unfinished
        Files.writeString(dest.resolve("kavach-backup-20991231-235959.zip"), "x");     // not ours

        assertThat(service.lastBackupTime())
                .contains(java.time.LocalDateTime.of(2026, 12, 3, 18, 5, 0));
    }

    @Test
    void lastBackupTimeIsEmptyWhenTheDestinationFolderIsGone() throws Exception {
        service.setDestination(dest.toString());
        Files.delete(dest);
        assertThat(service.lastBackupTime()).isEmpty();
    }

    @Test
    void backupIncludesRowsStillInTheWal() throws Exception {
        try (Connection writer = ds.getConnection(); Statement st = writer.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA wal_autocheckpoint=0");
            st.execute("CREATE TABLE t (v TEXT)");
            st.execute("INSERT INTO t VALUES ('in-the-wal')");
            // The row lives only in kavach.db-wal; a plain file copy of kavach.db would miss it.
            assertThat(Files.size(dataDir.resolve("kavach.db-wal"))).isGreaterThan(0);

            String name = service.backup(dest).file().getFileName().toString();

            try (Connection b = DriverManager.getConnection("jdbc:sqlite:" + dest.resolve(name));
                 Statement bs = b.createStatement();
                 ResultSet rs = bs.executeQuery("SELECT v FROM t")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("in-the-wal");
            }
        }
        assertThat(destFiles()).noneMatch(n -> n.endsWith(".part"));
    }

    @Test
    void keepsNewestFiveAndNeverTouchesUnrelatedFiles() throws Exception {
        for (int i = 1; i <= 7; i++) {
            Files.writeString(dest.resolve("kavach-backup-2020010" + i + "-120000.db"), "x");
        }
        // Same-second sequence files: -2 is newer than the unsuffixed name.
        Files.writeString(dest.resolve("kavach-backup-20200108-120000.db"), "x");
        Files.writeString(dest.resolve("kavach-backup-20200108-120000-2.db"), "x");
        Files.writeString(dest.resolve("notes.txt"), "keep");
        Files.writeString(dest.resolve("kavach-backup-latest.db"), "keep");
        Files.writeString(dest.resolve("kavach.db.backup-2020-01-01"), "keep");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }

        String fresh = service.backup(dest).file().getFileName().toString();

        List<String> files = destFiles();
        assertThat(files).contains("notes.txt", "kavach-backup-latest.db", "kavach.db.backup-2020-01-01", fresh);
        List<String> backups = files.stream().filter(n -> n.matches("^kavach-backup-\\d{8}-\\d{6}(-\\d+)?\\.db$")).toList();
        assertThat(backups).hasSize(5);
        assertThat(backups).contains("kavach-backup-20200108-120000.db", "kavach-backup-20200108-120000-2.db");
        assertThat(backups).doesNotContain("kavach-backup-20200101-120000.db", "kavach-backup-20200105-120000.db");
    }

    @Test
    void staleSnapshotPartIsRemoved() throws Exception {
        Files.writeString(dest.resolve("kavach-backup-20200101-120000.db.part"), "half");
        Files.writeString(dest.resolve("other.part"), "keep");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }

        service.backup(dest);

        assertThat(destFiles()).doesNotContain("kavach-backup-20200101-120000.db.part").contains("other.part");
    }

    @Test
    void backupsInTheSameSecondDoNotOverwriteEachOther() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }

        String a = service.backup(dest).file().getFileName().toString();
        String b = service.backup(dest).file().getFileName().toString();
        String c = service.backup(dest).file().getFileName().toString();

        assertThat(List.of(a, b, c)).doesNotHaveDuplicates();
        assertThat(destFiles()).containsExactlyInAnyOrder(a, b, c);
    }

    @Test
    void noDestinationConfiguredIsANoOp() throws Exception {
        service.runStartupBackup();

        assertThat(service.getDestination()).isNull();
        assertThat(destFiles()).isEmpty();
    }

    @Test
    void startupBackupWritesToTheConfiguredDestination() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }
        service.setDestination(dest.toString());

        service.runStartupBackup();

        assertThat(destFiles()).hasSize(1);
    }

    // ---- per-profile subfolder and owner marker ----

    private BackupService profileService(String profile, String vaultId) {
        return new BackupService(ds, dataDir, profile, new DocumentFileStore(dataDir), new BackupDatabaseReader(),
                documentRepository, () -> Optional.ofNullable(vaultId));
    }

    private void createTable() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }
    }

    @Test
    void profileBackupsGoIntoASubfolderOfTheChosenDestination() throws Exception {
        createTable();
        BackupService anita = profileService("Anita", "vault-1");
        anita.setDestination(dest.toString());

        Path file = anita.runNow().file();

        assertThat(file.getParent()).isEqualTo(dest.resolve("Anita"));
        assertThat(destFiles()).containsExactly("Anita");
        assertThat(anita.getDestination()).isEqualTo(dest.toString()); // the parent stays what the user chose
        assertThat(anita.effectiveFolder(dest)).isEqualTo(dest.resolve("Anita"));
        assertThat(anita.lastBackupTime()).isPresent();
    }

    @Test
    void noProfileBacksUpStraightIntoTheChosenFolder() throws Exception {
        createTable();
        BackupService plain = profileService("", "vault-1");

        Path file = plain.backup(dest).file();

        assertThat(file.getParent()).isEqualTo(dest);
        assertThat(plain.effectiveFolder(dest)).isEqualTo(dest);
    }

    @Test
    void profilesSharingADestinationDoNotPruneEachOther() throws Exception {
        createTable();
        Files.createDirectory(dest.resolve("Bob"));
        for (int i = 1; i <= 7; i++) {
            Files.writeString(dest.resolve("Bob").resolve("kavach-backup-2020010" + i + "-120000.db"), "x");
        }

        profileService("Anita", "vault-1").backup(dest);

        try (Stream<Path> s = Files.list(dest.resolve("Bob"))) {
            assertThat(s.count()).isEqualTo(7);
        }
    }

    @Test
    void firstBackupWritesTheOwnerMarkerAndClaimsAnUnmarkedFolder() throws Exception {
        createTable();
        Files.writeString(dest.resolve("kavach-backup-20200101-120000.db"), "old"); // unmarked, pre-existing

        profileService("", "vault-1").backup(dest);

        assertThat(dest.resolve("kavach-vault-id.txt")).hasContent("vault-1");
    }

    @Test
    void sameMarkerPasses() throws Exception {
        createTable();
        Files.writeString(dest.resolve("kavach-vault-id.txt"), "vault-1\n");
        BackupService same = profileService("", "vault-1");

        same.setDestination(dest.toString());
        same.backup(dest);

        assertThat(destFiles()).hasSize(2);
    }

    @Test
    void foreignMarkerRejectsBackupAndDestinationAndDeletesNothing() throws Exception {
        createTable();
        Files.writeString(dest.resolve("kavach-vault-id.txt"), "another-vault");
        for (int i = 1; i <= 7; i++) {
            Files.writeString(dest.resolve("kavach-backup-2020010" + i + "-120000.db"), "x");
        }
        BackupService mine = profileService("", "vault-1");

        assertThatThrownBy(() -> mine.backup(dest))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(BackupService.FOREIGN_FOLDER_MESSAGE);
        assertThatThrownBy(() -> mine.setDestination(dest.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(BackupService.FOREIGN_FOLDER_MESSAGE);

        assertThat(destFiles()).hasSize(8); // seven backups + marker, none pruned, none added
        assertThat(dest.resolve("kavach-vault-id.txt")).hasContent("another-vault");
        assertThat(mine.getDestination()).isNull();
    }

    @Test
    void foreignMarkerInTheProfileSubfolderIsRejected() throws Exception {
        Files.createDirectory(dest.resolve("Anita"));
        Files.writeString(dest.resolve("Anita").resolve("kavach-vault-id.txt"), "old-vault");

        assertThatThrownBy(() -> profileService("Anita", "vault-2").backup(dest))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("another Kavach vault");
    }

    @Test
    void markerCheckIsSkippedWhileTheVaultHasNoIdYet() throws Exception {
        createTable();
        Files.writeString(dest.resolve("kavach-vault-id.txt"), "another-vault");
        BackupService noId = profileService("", null);

        noId.backup(dest);

        assertThat(dest.resolve("kavach-vault-id.txt")).hasContent("another-vault");
    }

    // ---- document mirror ----

    private static final String DOC_A = "a".repeat(32);
    private static final String DOC_B = "b".repeat(32);

    private Path mirror() {
        return dest.resolve("kavach-documents");
    }

    private void createDocumentTable() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE document (id INTEGER PRIMARY KEY AUTOINCREMENT, file_id TEXT NOT NULL)");
        }
    }

    /** A live row plus its live .kvdoc file. */
    private void addDocument(String fileId, String content) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO document (file_id) VALUES ('" + fileId + "')");
        }
        Files.createDirectories(dataDir.resolve("documents"));
        Files.writeString(dataDir.resolve("documents/" + fileId + ".kvdoc"), content);
    }

    private void removeDocumentRow(String fileId) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM document WHERE file_id = '" + fileId + "'");
        }
    }

    private void liveIds(String... ids) {
        when(documentRepository.findAllFileIds()).thenReturn(List.of(ids));
    }

    private List<String> mirrorFiles() throws Exception {
        if (!Files.isDirectory(mirror())) return List.of();
        try (Stream<Path> s = Files.list(mirror())) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void backupCopiesReferencedDocumentFilesIntoTheMirrorAndReportsCounts() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        addDocument(DOC_B, "cipher-b");
        liveIds(DOC_A, DOC_B);

        BackupService.BackupResult result = service.backup(dest);

        assertThat(result.documentsCopied()).isEqualTo(2);
        assertThat(result.documentsMissing()).isZero();
        assertThat(mirrorFiles()).containsExactly(DOC_A + ".kvdoc", DOC_B + ".kvdoc");
        assertThat(Files.readString(mirror().resolve(DOC_A + ".kvdoc"))).isEqualTo("cipher-a");
    }

    @Test
    void secondBackupDoesNotRecopyUnchangedFiles() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        service.backup(dest);

        BackupService.BackupResult second = service.backup(dest);

        assertThat(second.documentsCopied()).isZero();
        assertThat(second.documentsMissing()).isZero();
    }

    @Test
    void mirrorFileOfADifferentSizeIsReplaced() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        Files.createDirectories(mirror());
        Files.writeString(mirror().resolve(DOC_A + ".kvdoc"), "short");

        service.backup(dest);

        assertThat(Files.readString(mirror().resolve(DOC_A + ".kvdoc"))).isEqualTo("cipher-a");
    }

    @Test
    void liveFileDeletionKeepsTheMirrorCopyAndCountsAsMissing() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        service.backup(dest);
        Files.delete(dataDir.resolve("documents/" + DOC_A + ".kvdoc"));

        BackupService.BackupResult second = service.backup(dest);

        assertThat(second.documentsMissing()).isEqualTo(1);
        assertThat(second.documentsCopied()).isZero();
        assertThat(Files.readString(mirror().resolve(DOC_A + ".kvdoc"))).isEqualTo("cipher-a");
    }

    @Test
    void mirrorCopyIsPrunedOnlyAfterEveryKeptBackupStoppedReferencingIt() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        service.backup(dest);            // backup 1 references A
        removeDocumentRow(DOC_A);        // the user deletes the document
        liveIds();

        for (int i = 2; i <= 5; i++) {   // backups 2..5: backup 1 is still among the newest 5
            service.backup(dest);
            assertThat(mirrorFiles()).containsExactly(DOC_A + ".kvdoc");
        }
        service.backup(dest);            // backup 6 rotates backup 1 out

        assertThat(mirrorFiles()).isEmpty();
    }

    @Test
    void mirrorIsNotPrunedWhenAKeptBackupCannotBeRead() throws Exception {
        createDocumentTable();
        Files.createDirectories(mirror());
        Files.writeString(mirror().resolve(DOC_A + ".kvdoc"), "orphan?");
        Files.writeString(dest.resolve("kavach-backup-20200101-120000.db"), "not a database");

        service.backup(dest);

        assertThat(mirrorFiles()).containsExactly(DOC_A + ".kvdoc");
    }

    @Test
    void mirrorPruneOnlyTouchesStrictlyNamedKvdocFiles() throws Exception {
        createDocumentTable();
        Files.createDirectories(mirror());
        Files.writeString(mirror().resolve(DOC_A + ".kvdoc"), "orphan");
        Files.writeString(mirror().resolve("notes.txt"), "keep");
        Files.writeString(mirror().resolve("UPPERCASE0123456789ABCDEF01234567.kvdoc"), "keep");

        service.backup(dest);

        assertThat(mirrorFiles()).containsExactly("UPPERCASE0123456789ABCDEF01234567.kvdoc", "notes.txt");
    }

    @Test
    void mirrorKeepsFilesTheLiveDatabaseStillReferences() throws Exception {
        createDocumentTable();
        Files.createDirectories(mirror());
        Files.writeString(mirror().resolve(DOC_A + ".kvdoc"), "uploaded after the snapshot");
        liveIds(DOC_A);

        service.backup(dest);

        assertThat(mirrorFiles()).containsExactly(DOC_A + ".kvdoc");
    }

    @Test
    void snapshotIsNotFinalizedWhenMirroringFails() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        // A regular file where the mirror directory should be makes the copy fail.
        Files.writeString(mirror(), "in the way");

        assertThatThrownBy(() -> service.backup(dest)).isInstanceOf(java.io.IOException.class);

        assertThat(destFiles()).containsExactly("kavach-documents");
    }

    @Test
    void snapshotIsFinalizedOnlyAfterTheMirrorHoldsItsFiles() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);
        BackupDatabaseReader spy = new BackupDatabaseReader() {
            @Override
            public java.util.Set<String> fileIds(Path database) throws java.io.IOException {
                // While the snapshot is still a .part there must be no finished backup yet.
                if (!database.getFileName().toString().endsWith(".part")) {
                    return super.fileIds(database);
                }
                try (Stream<Path> s = Files.list(dest)) {
                    assertThat(s.map(p -> p.getFileName().toString())).noneMatch(n -> n.endsWith(".db"));
                }
                return super.fileIds(database);
            }
        };
        BackupService ordered = new BackupService(ds, dataDir, new DocumentFileStore(dataDir), spy, documentRepository);

        ordered.backup(dest);

        assertThat(destFiles()).anyMatch(n -> n.endsWith(".db")).noneMatch(n -> n.endsWith(".part"));
        assertThat(mirrorFiles()).containsExactly(DOC_A + ".kvdoc");
    }

    @Test
    void staleMirrorPartFilesAreRemoved() throws Exception {
        createDocumentTable();
        Files.createDirectories(mirror());
        Files.writeString(mirror().resolve(DOC_A + ".kvdoc.part"), "half");
        Files.writeString(mirror().resolve("other.part"), "keep");
        liveIds(DOC_B);

        service.backup(dest);

        assertThat(mirrorFiles()).contains("other.part").doesNotContain(DOC_A + ".kvdoc.part");
    }

    @Test
    void backupOfAPreDocumentsDatabaseWorksAndCopiesNothing() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (v TEXT)");
        }

        BackupService.BackupResult result = service.backup(dest);

        assertThat(result.documentsCopied()).isZero();
        assertThat(result.documentsMissing()).isZero();
        assertThat(mirrorFiles()).isEmpty();
        assertThat(Files.exists(mirror())).isFalse();
    }

    @Test
    void readingKeptBackupsLeavesNoWalOrShmFilesInTheDestination() throws Exception {
        createDocumentTable();
        addDocument(DOC_A, "cipher-a");
        liveIds(DOC_A);

        service.backup(dest);
        service.backup(dest);

        assertThat(destFiles()).noneMatch(n -> n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal"));
    }

    // ---- startup backup postponed while plain item text is held ----

    /** The tables the gate reads, with one held row and the given plaintext_scrubbed flag. */
    private void heldRow(int scrubbed) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE credential_plain (credential_id INTEGER PRIMARY KEY, purpose TEXT)");
            st.execute("CREATE TABLE vault_user (id INTEGER PRIMARY KEY, plaintext_scrubbed INTEGER NOT NULL)");
            st.execute("INSERT INTO credential_plain VALUES (1, 'held')");
            st.execute("INSERT INTO vault_user VALUES (1, " + scrubbed + ")");
        }
    }

    @Test
    void startupBackupIsPostponedWhileTextIsHeldAndNoUnlockHasConvertedIt() throws Exception {
        heldRow(0);
        service.setDestination(dest.toString());

        service.runStartupBackup();

        assertThat(destFiles()).isEmpty();
        assertThat(service.isStartupBackupPostponed()).isTrue();
    }

    @Test
    void thePostponedBackupRunsWhenTheConversionEventArrives() throws Exception {
        heldRow(0);
        service.setDestination(dest.toString());
        service.runStartupBackup();

        service.onItemTextConverted();

        assertThat(destFiles()).hasSize(1);
        assertThat(service.isStartupBackupPostponed()).isFalse();
        service.onItemTextConverted(); // already done: no second backup
        assertThat(destFiles()).hasSize(1);
    }

    @Test
    void theConversionEventDoesNotBackUpWhenNothingWasPostponed() throws Exception {
        createTable();
        service.setDestination(dest.toString());

        service.onItemTextConverted();

        assertThat(destFiles()).isEmpty();
    }

    @Test
    void aFailedPostponedBackupStaysPendingForTheNextUnlock() throws Exception {
        heldRow(0);
        service.setDestination(dest.toString());
        service.runStartupBackup();
        Files.delete(dest); // the destination folder is gone

        service.onItemTextConverted();
        assertThat(service.isStartupBackupPostponed()).isTrue();

        Files.createDirectory(dest);
        service.onItemTextConverted();
        assertThat(destFiles()).hasSize(1);
        assertThat(service.isStartupBackupPostponed()).isFalse();
    }

    @Test
    void aDamagedRowStillHeldAfterAnUnlockDoesNotPostponeBackupsAgain() throws Exception {
        heldRow(1); // the conversion and scrub finished once; the damaged-key row stays held (D3)
        service.setDestination(dest.toString());

        service.runStartupBackup();

        assertThat(destFiles()).hasSize(1);
        assertThat(service.isStartupBackupPostponed()).isFalse();
    }

    @Test
    void startupBackupRunsWhenNothingIsHeld() throws Exception {
        heldRow(0);
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM credential_plain");
        }
        service.setDestination(dest.toString());

        service.runStartupBackup();

        assertThat(destFiles()).hasSize(1);
    }

    @Test
    void aDatabaseWithoutTheHoldingTableHasNothingHeld() throws Exception {
        createTable();
        assertThat(service.plainItemTextWaiting()).isFalse();
    }

    @Test
    void ifTheDatabaseCannotBeAskedTextIsAssumedHeld() throws Exception {
        javax.sql.DataSource broken = mock(javax.sql.DataSource.class);
        when(broken.getConnection()).thenThrow(new SQLException("locked"));
        BackupService blind = new BackupService(broken, dataDir, new DocumentFileStore(dataDir),
                new BackupDatabaseReader(), documentRepository);
        blind.setDestination(dest.toString());

        blind.runStartupBackup();

        assertThat(destFiles()).isEmpty();
        assertThat(blind.isStartupBackupPostponed()).isTrue();
    }

    @Test
    void backUpNowIsNotPostponed() throws Exception {
        // It needs an unlocked vault, and every unlock converts first; rows still held are
        // damaged-key rows that stay plain by design.
        heldRow(0);
        service.setDestination(dest.toString());

        service.runNow();

        assertThat(destFiles()).hasSize(1);
    }

    @Test
    void theEventTypeCarriesNoData() {
        assertThat(ItemTextConvertedEvent.class.getRecordComponents()).isEmpty();
    }
}
