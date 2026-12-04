package com.kavach.document;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Owns the on-disk layout of encrypted documents: {@code <data dir>/documents/<fileId>.kvdoc}.
 * Callers hand it ciphertext only; it never sees keys or plaintext. A file id is 32 lowercase
 * hex characters and is validated before it is ever resolved to a path, so no id can escape
 * the documents directory.
 *
 * Files are written to {@code <fileId>.kvdoc.tmp}, fsynced, then moved into place atomically,
 * so a crash never leaves a half-written .kvdoc.
 */
@Component
public class DocumentFileStore {

    public static final String EXTENSION = ".kvdoc";
    public static final String TEMP_SUFFIX = ".kvdoc.tmp";
    public static final String DOCUMENTS_DIR = "documents";
    public static final String ORPHANED_DIR = "orphaned";

    private static final Pattern FILE_ID = Pattern.compile("^[0-9a-f]{32}$");
    private static final Pattern KVDOC_NAME = Pattern.compile("^([0-9a-f]{32})\\.kvdoc$");
    private static final int MOVE_ATTEMPTS = 3;
    private static final long MOVE_RETRY_DELAY_MS = 100;

    private final SecureRandom secureRandom = new SecureRandom();
    private final Path documentsDir;

    @Autowired
    public DocumentFileStore(@Value("${kavach.data.dir:${user.home}/.kavach}") String dataDir) {
        this(Path.of(dataDir));
    }

    public DocumentFileStore(Path dataDir) {
        this.documentsDir = dataDir.resolve(DOCUMENTS_DIR);
    }

    public static boolean isValidFileId(String fileId) {
        return fileId != null && FILE_ID.matcher(fileId).matches();
    }

    /** True when the file name is exactly {@code <32 hex>.kvdoc}. */
    public static boolean isKvdocName(String fileName) {
        return KVDOC_NAME.matcher(fileName).matches();
    }

    /** A fresh random file id: 128 bits from SecureRandom as 32 lowercase hex characters. */
    public String newFileId() {
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public Path path(String fileId) {
        requireValid(fileId);
        return documentsDir.resolve(fileId + EXTENSION);
    }

    public Path documentsDir() {
        return documentsDir;
    }

    public boolean exists(String fileId) {
        return Files.isRegularFile(path(fileId));
    }

    public long lastModifiedMillis(String fileId) throws IOException {
        return Files.getLastModifiedTime(path(fileId)).toMillis();
    }

    /** Writes ciphertext durably: temp file, fsync, atomic move. Never leaves a .tmp behind. */
    public void write(String fileId, byte[] ciphertext) throws IOException {
        Path target = path(fileId);
        Path temp = documentsDir.resolve(fileId + TEMP_SUFFIX);
        Files.createDirectories(documentsDir);
        Files.deleteIfExists(temp);
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(ciphertext);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            moveWithRetry(temp, target);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(temp);
            throw e;
        }
    }

    /** Reads the whole file; throws NoSuchFileException if it is not there. */
    public byte[] read(String fileId) throws IOException {
        return Files.readAllBytes(path(fileId));
    }

    public void delete(String fileId) throws IOException {
        Files.deleteIfExists(path(fileId));
    }

    /** Moves a file to documents/orphaned/ instead of deleting it. */
    public void quarantine(String fileId) throws IOException {
        Path source = path(fileId);
        Path orphaned = documentsDir.resolve(ORPHANED_DIR);
        Files.createDirectories(orphaned);
        moveWithRetry(source, orphaned.resolve(fileId + EXTENSION));
    }

    /** File ids of every {@code <32 hex>.kvdoc} directly in the documents directory. */
    public List<String> listFileIds() throws IOException {
        List<String> ids = new ArrayList<>();
        if (!Files.isDirectory(documentsDir)) {
            return ids;
        }
        try (Stream<Path> files = Files.list(documentsDir)) {
            files.filter(Files::isRegularFile).forEach(p -> {
                var m = KVDOC_NAME.matcher(p.getFileName().toString());
                if (m.matches()) {
                    ids.add(m.group(1));
                }
            });
        }
        return ids;
    }

    /**
     * Deletes leftover {@code *.kvdoc.tmp} files from interrupted writes; returns how many.
     * A temp file modified at or after {@code startedAtMillis} (this JVM's start) may belong to
     * an upload in flight right now, so it is left alone, the same rule as for orphan files.
     */
    public int deleteTempFiles(long startedAtMillis) throws IOException {
        if (!Files.isDirectory(documentsDir)) {
            return 0;
        }
        List<Path> temps;
        try (Stream<Path> files = Files.list(documentsDir)) {
            temps = files.filter(p -> p.getFileName().toString().endsWith(TEMP_SUFFIX)).toList();
        }
        int deleted = 0;
        for (Path temp : temps) {
            try {
                if (Files.getLastModifiedTime(temp).toMillis() >= startedAtMillis) {
                    continue;
                }
            } catch (NoSuchFileException e) {
                continue; // finished and renamed into place between the listing and now
            }
            if (Files.deleteIfExists(temp)) {
                deleted++;
            }
        }
        return deleted;
    }

    // Antivirus and sync clients briefly lock freshly written files on Windows.
    private static void moveWithRetry(Path source, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AccessDeniedException e) {
                if (attempt >= MOVE_ATTEMPTS) {
                    throw e;
                }
                try {
                    Thread.sleep(MOVE_RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static void requireValid(String fileId) {
        if (!isValidFileId(fileId)) {
            throw new IllegalArgumentException("Invalid document file id");
        }
    }
}
