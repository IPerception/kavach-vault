package com.kavach.backup;

import com.kavach.document.DocumentFileStore;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

/**
 * Reads the document file ids out of a backup database. The file is opened read-only and
 * immutable, so SQLite takes no locks and never creates -wal / -shm files next to it in the
 * backup destination.
 */
@Component
public class BackupDatabaseReader {

    /**
     * Read-only, immutable JDBC URL for an absolute path. SQLite accepts a {@code file:} URI
     * only with an empty authority, so this is built by hand rather than with
     * {@code Path.toUri()}, which turns a UNC path into {@code file://nas/share/x.db}
     * (host "nas") that SQLite rejects. Drive paths give {@code file:///C:/...} and UNC
     * paths {@code file:////nas/share/x.db}.
     */
    static String jdbcUrl(String absolutePath) {
        String path = absolutePath.replace((char) 92, '/');
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        StringBuilder uri = new StringBuilder("jdbc:sqlite:file://");
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '/' || c == ':' || c == '.' || c == '-' || c == '_' || c == '~';
            if (plain) {
                uri.append(c);
            } else {
                uri.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return uri.append("?mode=ro&immutable=1").toString();
    }

    /**
     * File ids referenced by the document table of the given database; empty when the
     * database predates documents (no document table). Malformed ids are ignored.
     *
     * @throws IOException if the file cannot be opened or queried (callers must then treat
     *                     the backup as unreadable, never as "references nothing")
     */
    public Set<String> fileIds(Path database) throws IOException {
        String url = jdbcUrl(database.toAbsolutePath().toString());
        try (Connection conn = DriverManager.getConnection(url);
             Statement st = conn.createStatement()) {
            boolean hasTable;
            try (ResultSet rs = st.executeQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'document'")) {
                hasTable = rs.next();
            }
            Set<String> ids = new HashSet<>();
            if (hasTable) {
                try (ResultSet rs = st.executeQuery("SELECT file_id FROM document")) {
                    while (rs.next()) {
                        String id = rs.getString(1);
                        if (DocumentFileStore.isValidFileId(id)) {
                            ids.add(id);
                        }
                    }
                }
            }
            return ids;
        } catch (SQLException e) {
            throw new IOException("Cannot read backup database " + database.getFileName() + ": " + e.getMessage(), e);
        }
    }
}
