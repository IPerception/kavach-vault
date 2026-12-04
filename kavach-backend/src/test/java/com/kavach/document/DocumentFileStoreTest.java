package com.kavach.document;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentFileStoreTest {

    @TempDir
    Path dataDir;

    DocumentFileStore store;

    @BeforeEach
    void setUp() {
        store = new DocumentFileStore(dataDir);
    }

    private List<String> documentFiles() throws Exception {
        try (Stream<Path> s = Files.list(dataDir.resolve("documents"))) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void newFileIdsAre32LowercaseHexAndUnique() {
        String a = store.newFileId();
        String b = store.newFileId();

        assertThat(a).matches("^[0-9a-f]{32}$");
        assertThat(DocumentFileStore.isValidFileId(a)).isTrue();
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void writeThenReadRoundTripsAndLeavesNoTempFile() throws Exception {
        String id = store.newFileId();
        byte[] data = {1, 2, 3, 4, 5};

        store.write(id, data);

        assertThat(store.exists(id)).isTrue();
        assertThat(store.read(id)).isEqualTo(data);
        assertThat(documentFiles()).containsExactly(id + ".kvdoc");
    }

    @Test
    void failedWriteLeavesNoTempFile() throws Exception {
        String id = store.newFileId();
        // A directory where the .kvdoc should go makes the final move fail.
        Files.createDirectories(store.path(id).resolve("blocker"));

        assertThatThrownBy(() -> store.write(id, new byte[]{1})).isInstanceOf(java.io.IOException.class);

        assertThat(documentFiles()).noneMatch(n -> n.endsWith(".tmp"));
    }

    @Test
    void invalidFileIdsAreRejectedBeforeAnyPathIsResolved() {
        for (String bad : new String[]{"../../etc/passwd", "ABCDEF0123456789ABCDEF0123456789",
                "abc", "", "0123456789abcdef0123456789abcde/", "0123456789abcdef0123456789abcdef.kvdoc", null}) {
            assertThatThrownBy(() -> store.path(bad)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.write(bad, new byte[]{1})).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.read(bad)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.delete(bad)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.quarantine(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(Files.exists(dataDir.resolve("documents"))).isFalse();
    }

    @Test
    void readOfMissingFileThrowsNoSuchFile() {
        assertThatThrownBy(() -> store.read(store.newFileId())).isInstanceOf(NoSuchFileException.class);
    }

    @Test
    void deleteRemovesTheFileAndIsIdempotent() throws Exception {
        String id = store.newFileId();
        store.write(id, new byte[]{1});

        store.delete(id);
        store.delete(id);

        assertThat(store.exists(id)).isFalse();
    }

    @Test
    void quarantineMovesToOrphanedInsteadOfDeleting() throws Exception {
        String id = store.newFileId();
        store.write(id, new byte[]{9});

        store.quarantine(id);

        assertThat(store.exists(id)).isFalse();
        assertThat(Files.readAllBytes(dataDir.resolve("documents/orphaned/" + id + ".kvdoc"))).containsExactly(9);
    }

    @Test
    void listFileIdsOnlyReturnsStrictlyNamedKvdocFiles() throws Exception {
        String id = store.newFileId();
        store.write(id, new byte[]{1});
        Path dir = dataDir.resolve("documents");
        Files.writeString(dir.resolve("notes.txt"), "x");
        Files.writeString(dir.resolve("UPPERCASE0123456789ABCDEF01234567.kvdoc"), "x");
        Files.writeString(dir.resolve(store.newFileId() + ".kvdoc.tmp"), "x");
        Files.createDirectories(dir.resolve("orphaned"));

        assertThat(store.listFileIds()).containsExactly(id);
    }

    @Test
    void deleteTempFilesOnlyRemovesKvdocTmp() throws Exception {
        store.write(store.newFileId(), new byte[]{1});
        Path dir = dataDir.resolve("documents");
        Files.writeString(dir.resolve(store.newFileId() + ".kvdoc.tmp"), "half");
        Files.writeString(dir.resolve("other.tmp"), "keep");

        assertThat(store.deleteTempFiles(System.currentTimeMillis() + 60_000)).isEqualTo(1);

        assertThat(documentFiles()).contains("other.tmp").hasSize(2);
    }

    @Test
    void deleteTempFilesSkipsTempFilesModifiedAtOrAfterStartup() throws Exception {
        Path dir = dataDir.resolve("documents");
        Files.createDirectories(dir);
        long jvmStart = System.currentTimeMillis();
        Path old = dir.resolve(store.newFileId() + ".kvdoc.tmp");
        Path inFlight = dir.resolve(store.newFileId() + ".kvdoc.tmp");
        Path exactlyAtStart = dir.resolve(store.newFileId() + ".kvdoc.tmp");
        Files.writeString(old, "stale");
        Files.writeString(inFlight, "writing now");
        Files.writeString(exactlyAtStart, "boundary");
        Files.setLastModifiedTime(old, FileTime.fromMillis(jvmStart - 10_000));
        Files.setLastModifiedTime(inFlight, FileTime.fromMillis(jvmStart + 5_000));
        Files.setLastModifiedTime(exactlyAtStart, FileTime.fromMillis(jvmStart));

        assertThat(store.deleteTempFiles(jvmStart)).isEqualTo(1);

        assertThat(old).doesNotExist();
        assertThat(inFlight).exists();
        assertThat(exactlyAtStart).exists();
    }

    @Test
    void deleteTempFilesWithNoDirectoryIsANoOp() throws Exception {
        assertThat(store.deleteTempFiles(Long.MAX_VALUE)).isZero();
        assertThat(store.listFileIds()).isEmpty();
    }
}
