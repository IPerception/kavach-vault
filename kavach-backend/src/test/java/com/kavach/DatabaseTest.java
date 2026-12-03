package com.kavach;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class DatabaseTest {

    @Autowired
    DataSource dataSource;

    @Test
    void sqliteConnects() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            assertThat(conn.isValid(2)).isTrue();
        }
    }

    @Test
    void walModeIsEnabled() throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA journal_mode")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("wal");
        }
    }

    @Test
    void foreignKeysAreEnabled() throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void perConnectionPragmasSurviveConnectionReplacement() throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        org.sqlite.SQLiteConnection first;
        try (Connection conn = hikari.getConnection()) {
            first = conn.unwrap(org.sqlite.SQLiteConnection.class);
        }

        // Hikari does this when maxLifetime elapses.
        hikari.getHikariPoolMXBean().softEvictConnections();

        try (Connection conn = hikari.getConnection();
             Statement stmt = conn.createStatement()) {
            assertThat(conn.unwrap(org.sqlite.SQLiteConnection.class)).isNotSameAs(first);
            try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
            try (ResultSet rs = stmt.executeQuery("PRAGMA secure_delete")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
        }
    }
}
