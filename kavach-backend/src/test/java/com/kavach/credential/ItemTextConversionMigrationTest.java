package com.kavach.credential;

import com.kavach.auth.AuthService;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.dto.CredentialSummaryDto;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.exception.DuplicateCredentialException;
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
import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The whole upgrade, from a database shaped like v1.8.0: plain-text items with real crypto,
 * then changeset 014 at startup, then the conversion at the first unlock. Runs against its own
 * database file in a temp folder. The tests are ordered: they walk one vault through
 * migrated -> converted -> converted again.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ItemTextConversionMigrationTest {

    private static final String PASSWORD = "P@ssw0rd!2024X";

    private static final String BANK = "Bank \u00e9\u00e8 \u4e2d\u6587";
    private static final String BANK_USER = "us\u00e9r-bank";
    private static final String BANK_URL = "https://bank.example/login";
    private static final String BANK_NOTES = "pin is on the fridge";
    private static final String GMAIL = "Gmail";
    private static final String GMAIL_USER = "alice@gmail.com";
    private static final String WIFI = "Wifi code";
    private static final String BROKEN = "Broken item title";
    private static final String BROKEN_USER = "broken-user";

    private static final Path DIR = createDir();
    private static final EncryptionService CRYPTO = new EncryptionService();
    // Ids of the rows inserted into the v1.8.0 database, by title.
    private static final Map<String, Long> IDS = new java.util.LinkedHashMap<>();

    static {
        buildLegacyDatabase();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DIR.resolve("kavach.db"));
    }

    @Autowired AuthService authService;
    @Autowired CredentialService credentialService;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;

    @AfterAll
    static void deleteTempDir() {
        // Best effort: the application context still holds the database open until the JVM ends.
        try {
            FileSystemUtils.deleteRecursively(DIR);
        } catch (IOException | RuntimeException ignored) {
            // a temp folder left behind is harmless
        }
    }

    @Test
    @Order(1)
    void migration_holdsEveryPlainValueInTheHoldingTable_andChangesNothingElse() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isEqualTo(4);
        Map<String, Object> bank = jdbc.queryForMap(
                "SELECT * FROM credential_plain WHERE credential_id = ?", IDS.get(BANK));
        assertThat(bank).containsEntry("purpose", BANK).containsEntry("username", BANK_USER)
                .containsEntry("url", BANK_URL).containsEntry("notes", BANK_NOTES)
                .containsEntry("tags", "money, personal");
        Map<String, Object> wifi = jdbc.queryForMap(
                "SELECT * FROM credential_plain WHERE credential_id = ?", IDS.get(WIFI));
        assertThat(wifi.get("url")).isNull();
        assertThat(wifi.get("tags")).isNull();

        // The plain columns are gone; the new ones are empty until the first unlock.
        List<String> columns = jdbc.queryForList("SELECT name FROM pragma_table_info('credential')", String.class);
        assertThat(columns).doesNotContain("purpose", "username", "url", "notes", "tags")
                .contains("details_encrypted", "title_mac", "encrypted_password", "dek_encrypted");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential WHERE details_encrypted IS NOT NULL "
                + "OR title_mac IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT plaintext_scrubbed FROM vault_user", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT title_key_encrypted IS NULL FROM vault_user", Integer.class))
                .isEqualTo(1);
        // Pre-conversion, an item lists from the holding table (the key is not even needed).
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential", Integer.class)).isEqualTo(4);
    }

    @Test
    @Order(2)
    void firstLogin_encryptsEveryItem_andLeavesOnlyTheBrokenOneHeld() throws Exception {
        authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

        List<CredentialSummaryDto> items = credentialService.list("alice");
        assertThat(items).hasSize(4);
        CredentialSummaryDto bank = item(items, BANK);
        assertThat(bank.getUsername()).isEqualTo(BANK_USER);
        assertThat(bank.getUrl()).isEqualTo(BANK_URL);
        assertThat(bank.getNotes()).isEqualTo(BANK_NOTES);
        assertThat(bank.getTags()).containsExactly("money", "personal");
        assertThat(bank.isFavourite()).isTrue();
        CredentialSummaryDto gmail = item(items, GMAIL);
        assertThat(gmail.getUsername()).isEqualTo(GMAIL_USER);
        assertThat(gmail.getUrl()).isEmpty();
        assertThat(gmail.getNotes()).isNull();
        assertThat(gmail.getTags()).isEmpty();
        CredentialSummaryDto wifi = item(items, WIFI);
        assertThat(wifi.getCredentialType()).isEqualTo("NOTE");
        assertThat(wifi.getUsername()).isEmpty();
        assertThat(wifi.getUrl()).isNull();

        // Converted rows have a blob and a MAC, and their plain copy is gone.
        for (String title : List.of(BANK, GMAIL, WIFI)) {
            assertThat(jdbc.queryForObject("SELECT details_encrypted IS NOT NULL AND length(title_mac) = 32 "
                    + "FROM credential WHERE id = ?", Integer.class, IDS.get(title))).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain WHERE credential_id = ?",
                    Integer.class, IDS.get(title))).isZero();
        }

        // The item whose DEK no longer opens (already broken before the upgrade) stays plain
        // and keeps listing with its plain title.
        CredentialSummaryDto broken = item(items, BROKEN);
        assertThat(broken.getUsername()).isEqualTo(BROKEN_USER);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT details_encrypted IS NULL AND title_mac IS NULL "
                + "FROM credential WHERE id = ?", Integer.class, IDS.get(BROKEN))).isEqualTo(1);

        // A title key now exists, and the file was scrubbed at the same unlock.
        assertThat(jdbc.queryForObject("SELECT length(title_key_encrypted) > 0 FROM vault_user", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT plaintext_scrubbed FROM vault_user", Integer.class)).isEqualTo(1);
    }

    @Test
    @Order(3)
    void afterConversion_aCopyOfTheDatabaseHoldsNoPlainText() throws Exception {
        Path copy = DIR.resolve("copy-after-conversion.db");
        try (Connection connection = dataSource.getConnection(); Statement st = connection.createStatement()) {
            st.execute("VACUUM INTO '" + copy.toString().replace("'", "''") + "'");
        }
        byte[] bytes = Files.readAllBytes(copy);

        // The broken item is deliberately still plain, so its text is the only one allowed.
        for (String secret : List.of(BANK, BANK_USER, BANK_URL, BANK_NOTES, GMAIL, GMAIL_USER, WIFI,
                "money", "personal")) {
            assertThat(contains(bytes, secret.getBytes(StandardCharsets.UTF_8)))
                    .as("UTF-8 copy of '%s'", secret).isFalse();
            assertThat(contains(bytes, secret.getBytes(StandardCharsets.UTF_16LE)))
                    .as("UTF-16LE copy of '%s'", secret).isFalse();
        }
        assertThat(contains(bytes, BROKEN.getBytes(StandardCharsets.UTF_8))).isTrue();
    }

    @Test
    @Order(4)
    void convertedItems_keepTheirUniqueTitles() {
        assertThatThrownBy(() -> credentialService.create(
                new CreateCredentialRequest(GMAIL, "x", "pw", "", "", null), "alice"))
                .isInstanceOf(DuplicateCredentialException.class);
        assertThatThrownBy(() -> credentialService.create(
                new CreateCredentialRequest(BANK, "x", "pw", "", "", null), "alice"))
                .isInstanceOf(DuplicateCredentialException.class);
        // The old rule was exact and case-sensitive, and still is.
        credentialService.create(new CreateCredentialRequest("gmail", "x", "pw", "", "", null), "alice");
    }

    @Test
    @Order(5)
    void secondLogin_changesNothing() throws Exception {
        Map<Long, byte[]> before = blobs();
        byte[] titleKeyBefore = jdbc.queryForObject("SELECT title_key_encrypted FROM vault_user", byte[].class);

        authService.login(new LoginRequest("alice", PASSWORD), "127.0.0.1");

        Map<Long, byte[]> after = blobs();
        assertThat(after.keySet()).isEqualTo(before.keySet());
        before.forEach((id, blob) -> assertThat(after.get(id)).as("blob of item %d", id).isEqualTo(blob));
        assertThat(jdbc.queryForObject("SELECT title_key_encrypted FROM vault_user", byte[].class))
                .isEqualTo(titleKeyBefore);
        // The broken item is still held, and still tried (and still skipped) every unlock.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isEqualTo(1);
        assertThat(credentialService.list("alice")).hasSize(5);
    }

    @Test
    @Order(6)
    void deletingTheBrokenItem_removesItsHeldText() {
        credentialService.delete(IDS.get(BROKEN), "alice");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential_plain", Integer.class)).isZero();
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getPurpose)
                .doesNotContain(BROKEN);
    }

    // --- helpers ---

    private Map<Long, byte[]> blobs() {
        Map<Long, byte[]> blobs = new java.util.TreeMap<>();
        jdbc.query("SELECT id, details_encrypted FROM credential WHERE details_encrypted IS NOT NULL",
                rs -> {
                    blobs.put(rs.getLong(1), rs.getBytes(2));
                });
        return blobs;
    }

    private static CredentialSummaryDto item(List<CredentialSummaryDto> items, String title) {
        return items.stream().filter(i -> title.equals(i.getPurpose())).findFirst()
                .orElseThrow(() -> new AssertionError("No item titled " + title));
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
            return Files.createTempDirectory("kavach-conversion-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A database as v1.8.0 left it: schema up to changeset 013 and plain-text items. */
    private static void buildLegacyDatabase() {
        String url = "jdbc:sqlite:" + DIR.resolve("kavach.db");
        try {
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
            userId = generatedKey(st);
        }

        insertLegacyItem(connection, userId, masterKey, BANK, BANK_USER, BANK_URL, BANK_NOTES,
                "money, personal", "PASSWORD", true, false);
        insertLegacyItem(connection, userId, masterKey, GMAIL, GMAIL_USER, "", null, null, "PASSWORD", false, false);
        insertLegacyItem(connection, userId, masterKey, WIFI, "", null, null, null, "NOTE", false, false);
        insertLegacyItem(connection, userId, masterKey, BROKEN, BROKEN_USER, null, null, null,
                "PASSWORD", false, true);
    }

    private static void insertLegacyItem(Connection connection, long userId, SecretKey masterKey, String title,
                                         String username, String url, String notes, String tags, String type,
                                         boolean favourite, boolean brokenDekRow) throws SQLException {
        byte[] dek = CRYPTO.generateDek();
        byte[] encryptedPassword = CRYPTO.encrypt(
                ("pw-of-" + title.length()).getBytes(StandardCharsets.UTF_8), CRYPTO.bytesToKey(dek));
        byte[] dekEncrypted = brokenDekRow ? new byte[60] : CRYPTO.encrypt(dek, masterKey);
        try (PreparedStatement st = connection.prepareStatement(
                "INSERT INTO credential (user_id, purpose, username, encrypted_password, dek_encrypted, "
                        + "created_at, updated_at, url, notes, tags, credential_type, favourite, "
                        + "password_changed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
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
            st.setString(11, type);
            st.setInt(12, favourite ? 1 : 0);
            st.setString(13, now);
            st.executeUpdate();
            IDS.put(title, generatedKey(st));
        }
    }

    /** The text format the application stores dates in (LocalDateTimeConverter). */
    private static String timestamp() {
        return LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS"));
    }

    private static long generatedKey(PreparedStatement st) throws SQLException {
        try (var keys = st.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
        }
    }
}
