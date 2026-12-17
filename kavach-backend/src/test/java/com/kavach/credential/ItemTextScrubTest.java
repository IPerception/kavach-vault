package com.kavach.credential;

import com.kavach.auth.AuthService;
import com.kavach.backup.BackupService;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.dto.request.LoginRequest;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The scrub and the postponed backup, from a database shaped like v1.8.0 with a backup
 * destination already set. Its acceptance test is raw bytes: after the first unlock no
 * converted item text may remain anywhere in kavach.db, kavach.db-wal or kavach.db-shm, nor in
 * the backup written after the conversion. One item has a damaged key and stays plain by design
 * (D3), which proves the byte scan can find text. Ordered: one vault walks through
 * not-unlocked -> converted -> scrub already done -> scrub blocked -> scrub retried.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ItemTextScrubTest {

    private static final String PASSWORD = "P@ssw0rd!2024X";

    // Unique, ASCII-only markers (the scan also looks for them as UTF-16LE).
    private static final String TITLE = "zq-title-marker-7731";
    private static final String USERNAME = "zq-username-marker-7731";
    private static final String URL = "https://zq-url-marker-7731.example";
    private static final String NOTES = "zq-notes-marker-7731";
    private static final String TAG = "zqtagmarker7731";
    private static final List<String> CONVERTED_MARKERS = List.of(TITLE, USERNAME, URL, NOTES, TAG);

    private static final String BROKEN_TITLE = "zq-broken-title-marker-5519";
    private static final String BROKEN_USERNAME = "zq-broken-username-marker-5519";

    private static final Path DIR = createDir();
    private static final Path DATA = DIR.resolve("data");
    private static final Path DEST = DIR.resolve("dest");
    private static final Path DB = DATA.resolve("kavach.db");
    private static final EncryptionService CRYPTO = new EncryptionService();

    static {
        buildLegacyDatabase();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB);
        registry.add("kavach.data.dir", DATA::toString);
    }

    @Autowired AuthService authService;
    @Autowired BackupService backupService;
    @Autowired JdbcTemplate jdbc;

    @AfterAll
    static void deleteTempDir() {
        try {
            FileSystemUtils.deleteRecursively(DIR);
        } catch (IOException | RuntimeException ignored) {
            // the context still holds the database open on Windows; a temp folder is harmless
        }
    }

    @Test
    @Order(1)
    void beforeAnyUnlock_theStartupBackupIsPostponed_andNothingIsWritten() throws Exception {
        waitFor("startup backup to be postponed", backupService::isStartupBackupPostponed);

        assertThat(backupFiles()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isEqualTo(2);
    }

    @Test
    @Order(2)
    void firstUnlock_leavesNoConvertedTextInTheDatabaseFiles() throws Exception {
        authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

        assertThat(jdbc.queryForObject("SELECT plaintext_scrubbed FROM vault_user", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isEqualTo(1);

        // The files are read while the application still has them open: that is the stricter test.
        for (String name : List.of("kavach.db", "kavach.db-wal", "kavach.db-shm")) {
            Path file = DATA.resolve(name);
            byte[] bytes = Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
            for (String marker : CONVERTED_MARKERS) {
                assertNoHit(bytes, marker, name);
            }
        }
        // The damaged-key item stays plain by design: it must be findable in the main file only,
        // which shows the scan works and that nothing was copied elsewhere.
        assertThat(contains(Files.readAllBytes(DB), BROKEN_TITLE.getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(contains(Files.readAllBytes(DB), BROKEN_USERNAME.getBytes(StandardCharsets.UTF_8))).isTrue();
        for (String name : List.of("kavach.db-wal", "kavach.db-shm")) {
            Path file = DATA.resolve(name);
            byte[] bytes = Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
            assertThat(contains(bytes, BROKEN_TITLE.getBytes(StandardCharsets.UTF_8))).as(name).isFalse();
        }
    }

    @Test
    @Order(3)
    void thePostponedBackup_runsAfterTheUnlock_andIsClean() throws Exception {
        waitFor("postponed backup", () -> !backupFiles().isEmpty());
        assertThat(backupService.isStartupBackupPostponed()).isFalse();

        List<Path> backups = backupFiles();
        assertThat(backups).hasSize(1);
        byte[] backup = Files.readAllBytes(backups.get(0));
        for (String marker : CONVERTED_MARKERS) {
            assertNoHit(backup, marker, "backup");
        }
        // The damaged-key item is held plain in the backup too, as it is in the vault.
        assertThat(contains(backup, BROKEN_TITLE.getBytes(StandardCharsets.UTF_8))).isTrue();
    }

    @Test
    @Order(4)
    void withTheFlagAlreadyTrue_noVacuumRuns() throws Exception {
        // VACUUM bumps the schema cookie; nothing else here does, so it shows whether one ran.
        long before = schemaVersion();

        authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

        assertThat(schemaVersion()).isEqualTo(before);
    }

    @Test
    @Order(5)
    void whenAnotherConnectionBlocksTheCheckpoint_loginSucceeds_andTheNextUnlockScrubs() throws Exception {
        jdbc.update("UPDATE vault_user SET plaintext_scrubbed = 0");
        long before = schemaVersion();

        // An outside program (a DB browser, a backup tool) with a read transaction open.
        try (Connection reader = DriverManager.getConnection("jdbc:sqlite:" + DB)) {
            reader.setAutoCommit(false);
            try (Statement st = reader.createStatement(); ResultSet rs = st.executeQuery("SELECT * FROM credential")) {
                while (rs.next()) {
                    // keep the snapshot
                }
            }

            authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

            assertThat(jdbc.queryForObject("SELECT plaintext_scrubbed FROM vault_user", Integer.class)).isZero();
            reader.rollback();
        }

        authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

        assertThat(jdbc.queryForObject("SELECT plaintext_scrubbed FROM vault_user", Integer.class)).isEqualTo(1);
        assertThat(schemaVersion()).isGreaterThan(before);
    }

    // --- helpers ---

    private long schemaVersion() {
        return jdbc.queryForObject("PRAGMA schema_version", Long.class);
    }

    private static List<Path> backupFiles() throws IOException {
        if (!Files.isDirectory(DEST)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(DEST)) {
            return files.filter(f -> f.getFileName().toString().matches("kavach-backup-.*\\.db")).toList();
        }
    }

    private interface Condition {
        boolean holds() throws Exception;
    }

    private static void waitFor(String what, Condition condition) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.holds()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    private static void assertNoHit(byte[] bytes, String marker, String where) {
        assertThat(contains(bytes, marker.getBytes(StandardCharsets.UTF_8)))
                .as("UTF-8 copy of '%s' in %s", marker, where).isFalse();
        assertThat(contains(bytes, marker.getBytes(StandardCharsets.UTF_16LE)))
                .as("UTF-16LE copy of '%s' in %s", marker, where).isFalse();
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static Path createDir() {
        try {
            return Files.createTempDirectory("kavach-scrub-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A v1.8.0 database (schema up to changeset 010) with plain-text items and a backup folder set. */
    private static void buildLegacyDatabase() {
        String url = "jdbc:sqlite:" + DB;
        try {
            Files.createDirectories(DATA);
            Files.createDirectories(DEST);
            Files.writeString(DATA.resolve("backup-destination.txt"), DEST.toString());
            // Liquibase closes the connection it is given, so the rows go in on a second one.
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(DriverManager.getConnection(url)));
            try (Liquibase liquibase = new Liquibase("db/changelog/test-v180-master.xml",
                    new ClassLoaderResourceAccessor(), database)) {
                liquibase.update();
            }
            try (Connection connection = DriverManager.getConnection(url)) {
                insertLegacyRows(connection);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not build the v1.8.0 test database", e);
        }
    }

    private static void insertLegacyRows(Connection connection) throws SQLException {
        byte[] salt = new KeyDerivationService().generateSalt();
        byte[] keyBytes = new KeyDerivationService().deriveKey(PASSWORD, salt);
        SecretKey masterKey = CRYPTO.bytesToKey(keyBytes);

        long userId;
        try (PreparedStatement st = connection.prepareStatement(
                "INSERT INTO vault_user (username, master_password_hash, pbkdf2_salt, email, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            st.setString(1, "alice");
            st.setString(2, new BCryptPasswordEncoder().encode(PASSWORD));
            st.setBytes(3, salt);
            st.setString(4, "alice@example.com");
            st.setString(5, timestamp());
            st.executeUpdate();
            try (ResultSet keys = st.getGeneratedKeys()) {
                keys.next();
                userId = keys.getLong(1);
            }
        }
        insertLegacyItem(connection, userId, masterKey, TITLE, USERNAME, URL, NOTES, TAG, false);
        insertLegacyItem(connection, userId, masterKey, BROKEN_TITLE, BROKEN_USERNAME, null, null, null, true);
    }

    private static void insertLegacyItem(Connection connection, long userId, SecretKey masterKey, String title,
                                         String username, String url, String notes, String tags,
                                         boolean brokenDekRow) throws SQLException {
        byte[] dek = CRYPTO.generateDek();
        byte[] encryptedPassword = CRYPTO.encrypt("a-password".getBytes(StandardCharsets.UTF_8),
                CRYPTO.bytesToKey(dek));
        byte[] dekEncrypted = brokenDekRow ? new byte[60] : CRYPTO.encrypt(dek, masterKey);
        try (PreparedStatement st = connection.prepareStatement(
                "INSERT INTO credential (user_id, purpose, username, encrypted_password, dek_encrypted, "
                        + "created_at, updated_at, url, notes, tags, credential_type, favourite, "
                        + "password_changed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            String now = timestamp();
            st.setLong(1, userId);
            st.setString(2, title);
            st.setString(3, username);
            st.setBytes(4, encryptedPassword);
            st.setBytes(5, dekEncrypted);
            st.setString(6, now);
            st.setString(7, now);
            st.setString(8, url);
            st.setString(9, notes);
            st.setString(10, tags);
            st.setString(11, "PASSWORD");
            st.setInt(12, 0);
            st.setString(13, now);
            st.executeUpdate();
        }
    }

    /** The text format the application stores dates in (LocalDateTimeConverter). */
    private static String timestamp() {
        return LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS"));
    }
}
