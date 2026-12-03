package com.kavach.backup;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class BackupServiceTest {

    @TempDir
    Path tmp;

    Path dataDir;
    Path dest;
    SQLiteDataSource ds;
    BackupService service;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = Files.createDirectory(tmp.resolve("data"));
        dest = Files.createDirectory(tmp.resolve("dest"));
        ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dataDir.resolve("kavach.db"));
        service = new BackupService(ds, dataDir);
    }

    private List<String> destFiles() throws Exception {
        try (Stream<Path> s = Files.list(dest)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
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

            String name = service.backup(dest);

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

        String fresh = service.backup(dest);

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

        String a = service.backup(dest);
        String b = service.backup(dest);
        String c = service.backup(dest);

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
}
