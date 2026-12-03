package com.kavach.config;

import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

@Configuration
public class DatabaseConfig {

    private final DataSource dataSource;

    public DatabaseConfig(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Applies critical SQLite PRAGMAs on every application startup.
     *
     * PRAGMA is a SQLite-specific directive that configures database engine behavior
     * at runtime. Unlike regular SQL, PRAGMAs are not persisted in the database file
     * and must be re-applied on each new connection.
     *
     * journal_mode=WAL (Write-Ahead Log):
     *   SQLite's default journal mode is "DELETE" — it locks the entire file during
     *   writes, blocking all readers. WAL mode separates reads from writes: readers
     *   see a consistent snapshot from the WAL file while a writer appends changes.
     *   This prevents the "database is locked" errors that occur under concurrent
     *   access and improves throughput for a local app that may have multiple
     *   open connections (e.g., app + Liquibase startup).
     *
     * foreign_keys=ON and secure_delete=ON (set via data-source properties):
     *   foreign_keys enforces referential integrity; secure_delete overwrites deleted
     *   content (e.g. wrapped DEKs) with zeros so it cannot be recovered from free pages.
     *
     * foreign_keys and secure_delete are per-connection, so they are NOT set here: they are
     * passed as Hikari data-source-properties (application.properties) and sqlite-jdbc
     * applies them to every new connection. Hikari replaces the connection after
     * maxLifetime (30 min), which previously dropped foreign_keys. Only journal_mode=WAL,
     * which is persistent in the database file, is applied here.
     */
    @PostConstruct
    public void applyPragmas() throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
        }
    }
}
