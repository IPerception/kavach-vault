package com.kavach;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the Liquibase migration scripts produce the correct schema.
 * Uses a separate DB file and enables Liquibase (overriding the test profile defaults)
 * so this test exercises the actual SQL changelogs, not JPA auto-DDL.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        // Separate DB file so this context's Liquibase run doesn't interfere with other tests.
        // Liquibase's incremental design means repeated runs are safe: already-applied
        // changesets are skipped, so the final schema is identical whether the DB is
        // fresh or was migrated incrementally across multiple test runs.
        "spring.datasource.url=jdbc:sqlite:./target/kavach-migration-test.db"
})
class LiquibaseMigrationTest {

    @Autowired
    DataSource dataSource;

    @Test
    void allFourTablesAreCreatedByMigration() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertTableExists(conn, "vault_user");
            assertTableExists(conn, "credential");
            assertTableExists(conn, "audit_log");
            assertTableExists(conn, "app_config");
        }
    }

    @Test
    void vaultUser_hasExpectedColumns() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertColumnExists(conn, "vault_user", "id");
            assertColumnExists(conn, "vault_user", "username");
            assertColumnExists(conn, "vault_user", "master_password_hash");
            assertColumnExists(conn, "vault_user", "pbkdf2_salt");
            assertColumnExists(conn, "vault_user", "email");
            assertColumnExists(conn, "vault_user", "created_at");
        }
    }

    @Test
    void document_hasExpectedColumnsAndIndex() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertTableExists(conn, "document");
            for (String column : new String[]{"id", "user_id", "title_encrypted", "mime_type", "size_bytes",
                    "file_id", "dek_encrypted", "created_at", "updated_at"}) {
                assertColumnExists(conn, "document", column);
            }
            try (var st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_document_user'")) {
                assertThat(rs.next()).isTrue();
            }
        }
    }

    @Test
    void credential_hasExpectedColumns() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertColumnExists(conn, "credential", "id");
            assertColumnExists(conn, "credential", "user_id");
            assertColumnExists(conn, "credential", "encrypted_password");
            assertColumnExists(conn, "credential", "dek_encrypted");
            assertColumnExists(conn, "credential", "created_at");
            assertColumnExists(conn, "credential", "updated_at");
        }
    }

    @Test
    void credential_itemTextIsEncrypted_plainColumnsAreGone() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertColumnExists(conn, "credential", "details_encrypted");
            assertColumnExists(conn, "credential", "title_mac");
            for (String column : new String[]{"purpose", "username", "url", "notes", "tags"}) {
                assertColumnMissing(conn, "credential", column);
            }
            assertThat(indexSql(conn, "uq_credential_user_title_mac"))
                    .contains("UNIQUE").contains("user_id").contains("title_mac");
            assertThat(indexSql(conn, "uq_credential_user_purpose")).isNull();
        }
    }

    @Test
    void credentialPlain_isTheHoldingTable() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertTableExists(conn, "credential_plain");
            for (String column : new String[]{"credential_id", "purpose", "username", "url", "notes", "tags"}) {
                assertColumnExists(conn, "credential_plain", column);
            }
        }
    }

    @Test
    void vaultUser_hasTitleKeyAndScrubbedFlag() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertColumnExists(conn, "vault_user", "title_key_encrypted");
            assertColumnExists(conn, "vault_user", "plaintext_scrubbed");
        }
    }

    private void assertTableExists(Connection conn, String tableName) throws Exception {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, tableName, new String[]{"TABLE"})) {
            assertThat(rs.next())
                    .as("Table '%s' should exist after Liquibase migration", tableName)
                    .isTrue();
        }
    }

    private void assertColumnMissing(Connection conn, String tableName, String columnName) throws Exception {
        try (ResultSet rs = conn.getMetaData().getColumns(null, null, tableName, columnName)) {
            assertThat(rs.next())
                    .as("Column '%s.%s' should be gone", tableName, columnName)
                    .isFalse();
        }
    }

    /** The CREATE statement of an index, or null when it does not exist. */
    private String indexSql(Connection conn, String indexName) throws Exception {
        try (var st = conn.prepareStatement("SELECT sql FROM sqlite_master WHERE type='index' AND name=?")) {
            st.setString(1, indexName);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void assertColumnExists(Connection conn, String tableName, String columnName) throws Exception {
        try (ResultSet rs = conn.getMetaData().getColumns(null, null, tableName, columnName)) {
            assertThat(rs.next())
                    .as("Column '%s.%s' should exist", tableName, columnName)
                    .isTrue();
        }
    }
}
