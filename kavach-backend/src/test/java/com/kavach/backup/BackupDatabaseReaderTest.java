package com.kavach.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BackupDatabaseReaderTest {

    private static final String ID_A = "a".repeat(32);
    private static final String ID_B = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path tmp;

    final BackupDatabaseReader reader = new BackupDatabaseReader();

    private List<String> names(Path dir) throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private Path createDb(Path dir, String name, boolean wal, String... fileIds) throws Exception {
        Path db = dir.resolve(name);
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement()) {
            if (wal) st.execute("PRAGMA journal_mode=WAL");
            st.execute("CREATE TABLE document (id INTEGER PRIMARY KEY, file_id TEXT NOT NULL)");
            for (String id : fileIds) {
                st.execute("INSERT INTO document (file_id) VALUES ('" + id + "')");
            }
        }
        return db;
    }

    @Test
    void readsFileIdsFromTheDocumentTable() throws Exception {
        Path db = createDb(tmp, "b.db", false, ID_A, ID_B);

        assertThat(reader.fileIds(db)).containsExactlyInAnyOrder(ID_A, ID_B);
    }

    @Test
    void databaseWithoutADocumentTableYieldsAnEmptySet() throws Exception {
        Path db = tmp.resolve("old.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE credential (id INTEGER)");
        }

        assertThat(reader.fileIds(db)).isEqualTo(Set.of());
    }

    @Test
    void malformedIdsAreIgnored() throws Exception {
        Path db = createDb(tmp, "b.db", false, ID_A, "../../evil", "SHORT");

        assertThat(reader.fileIds(db)).containsExactly(ID_A);
    }

    @Test
    void readingCreatesNoWalOrShmFilesEvenForAWalModeDatabase() throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("dest"));
        createDb(dir, "kavach-backup-20200101-120000.db", true, ID_A);
        // Closing the last connection checkpoints and removes the WAL files; start from that state.
        assertThat(names(dir)).containsExactly("kavach-backup-20200101-120000.db");

        Set<String> ids = reader.fileIds(dir.resolve("kavach-backup-20200101-120000.db"));

        assertThat(ids).containsExactly(ID_A);
        assertThat(names(dir)).containsExactly("kavach-backup-20200101-120000.db");
    }

    @Test
    void worksOnPathsWithSpacesAndSpecialCharacters() throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("my backups & more #1"));
        Path db = createDb(dir, "kavach-backup.db", false, ID_A);

        assertThat(reader.fileIds(db)).containsExactly(ID_A);
        assertThat(names(dir)).containsExactly("kavach-backup.db");
    }

    @Test
    void readOnlyOpenCannotModifyTheBackup() throws Exception {
        Path db = createDb(tmp, "b.db", false, ID_A);
        long sizeBefore = Files.size(db);

        reader.fileIds(db);

        assertThat(Files.size(db)).isEqualTo(sizeBefore);
        assertThat(names(tmp)).containsExactly("b.db");
    }

    @Test
    void anUnreadableFileIsAnErrorNotAnEmptySet() throws Exception {
        Path junk = tmp.resolve("junk.db");
        Files.writeString(junk, "this is not a database");

        assertThatThrownBy(() -> reader.fileIds(junk)).isInstanceOf(IOException.class);
    }

    @Test
    void aMissingFileIsAnErrorAndIsNotCreated() {
        Path missing = tmp.resolve("missing.db");

        assertThatThrownBy(() -> reader.fileIds(missing)).isInstanceOf(IOException.class);
        assertThat(Files.exists(missing)).isFalse();
    }

    @Test
    void jdbcUrlForADrivePathHasAnEmptyAuthority() {
        assertThat(BackupDatabaseReader.jdbcUrl("C:\\Backups\\kavach.db"))
                .isEqualTo("jdbc:sqlite:file:///C:/Backups/kavach.db?mode=ro&immutable=1");
    }

    @Test
    void jdbcUrlForAUncPathKeepsTheHostInThePath() {
        assertThat(BackupDatabaseReader.jdbcUrl("\\\\nas\\share\\kavach.db"))
                .isEqualTo("jdbc:sqlite:file:////nas/share/kavach.db?mode=ro&immutable=1");
    }

    @Test
    void jdbcUrlPercentEncodesSpacesAndSpecialCharacters() {
        assertThat(BackupDatabaseReader.jdbcUrl("C:\\My Backups\\a#b&c%d.db"))
                .isEqualTo("jdbc:sqlite:file:///C:/My%20Backups/a%23b%26c%25d.db?mode=ro&immutable=1");
    }

    @Test
    void jdbcUrlForAPosixPathHasAnEmptyAuthority() {
        assertThat(BackupDatabaseReader.jdbcUrl("/home/me/kavach.db"))
                .isEqualTo("jdbc:sqlite:file:///home/me/kavach.db?mode=ro&immutable=1");
    }
}
