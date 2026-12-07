package com.kavach.document;

import com.kavach.backup.BackupService;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Document;
import com.kavach.domain.VaultUser;
import com.kavach.dto.DocumentSummaryDto;
import com.kavach.dto.request.UpdateDocumentRequest;
import com.kavach.event.AuditEvent;
import com.kavach.exception.DocumentFileException;
import com.kavach.exception.DocumentNotFoundException;
import com.kavach.exception.InvalidOtpException;
import com.kavach.exception.UnsupportedDocumentTypeException;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import com.kavach.totp.TotpService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DocumentServiceTest {

    private static final String TITLE = "Passport-scan-7f3a9-title";
    private static final String MARKER = "SECRET-DOCUMENT-MARKER-4c1e";

    /** Real crypto, but remembers every key it hands out so tests can check they were zeroed. */
    static class RecordingEncryptionService extends EncryptionService {
        final List<byte[]> generatedDeks = new ArrayList<>();
        final List<byte[]> decrypted = new ArrayList<>();

        @Override
        public byte[] generateDek() {
            byte[] dek = super.generateDek();
            generatedDeks.add(dek);
            return dek;
        }

        @Override
        public byte[] decrypt(byte[] blob, SecretKey key) {
            byte[] out = super.decrypt(blob, key);
            decrypted.add(out);
            return out;
        }
    }

    @TempDir Path tmp;

    Path dataDir;
    Path backupDest;
    DocumentFileStore fileStore;
    RecordingEncryptionService encryption;
    SessionKeyStore sessionKeyStore;
    DocumentRepository documentRepository;
    VaultUserRepository userRepository;
    TotpService totpService;
    BackupService backupService;
    ApplicationEventPublisher publisher;
    DocumentService service;
    VaultUser alice;
    VaultUser bob;
    Map<Long, Document> rows;
    long nextId;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = Files.createDirectory(tmp.resolve("data"));
        backupDest = Files.createDirectory(tmp.resolve("dest"));
        fileStore = new DocumentFileStore(dataDir);
        encryption = new RecordingEncryptionService();
        sessionKeyStore = new SessionKeyStore();
        sessionKeyStore.storeKey(new SecretKeySpec(new byte[32], "AES"));
        documentRepository = mock(DocumentRepository.class);
        userRepository = mock(VaultUserRepository.class);
        totpService = mock(TotpService.class);
        backupService = mock(BackupService.class);
        when(backupService.effectiveFolder(any())).thenAnswer(inv -> inv.getArgument(0));
        publisher = mock(ApplicationEventPublisher.class);

        alice = VaultUser.builder().id(1L).username("alice").build();
        bob = VaultUser.builder().id(2L).username("bob").build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepository.findByUsername("bob")).thenReturn(Optional.of(bob));
        when(totpService.isValidCode("123456", "alice")).thenReturn(true);
        when(totpService.isValidCode("123456", "bob")).thenReturn(true);

        rows = new HashMap<>();
        nextId = 1;
        when(documentRepository.save(any(Document.class))).thenAnswer(inv -> {
            Document d = inv.getArgument(0);
            if (d.getId() == null) {
                d.setId(nextId++);
            }
            rows.put(d.getId(), d);
            return d;
        });
        // The real repository method is a targeted UPDATE; the fake touches only title and updated_at too.
        when(documentRepository.updateTitle(anyLong(), anyLong(), any(), any())).thenAnswer(inv -> {
            Document d = rows.get(inv.<Long>getArgument(0));
            if (d == null) return 0;
            d.setTitleEncrypted(inv.getArgument(2));
            d.setUpdatedAt(inv.getArgument(3));
            return 1;
        });
        when(documentRepository.findByIdAndUserId(anyLong(), anyLong())).thenAnswer(inv -> {
            Document d = rows.get(inv.<Long>getArgument(0));
            return d != null && d.getUser().getId().equals(inv.<Long>getArgument(1)) ? Optional.of(d) : Optional.empty();
        });
        when(documentRepository.findByUserIdOrderByUpdatedAtDesc(anyLong())).thenAnswer(inv -> rows.values().stream()
                .filter(d -> d.getUser().getId().equals(inv.<Long>getArgument(0)))
                .sorted((a, b) -> b.getUpdatedAt().compareTo(a.getUpdatedAt()))
                .toList());
        when(documentRepository.findAllFileIds()).thenAnswer(inv -> rows.values().stream().map(Document::getFileId).toList());
        doAnswer(inv -> {
            rows.remove(inv.<Document>getArgument(0).getId());
            return null;
        }).when(documentRepository).delete(any(Document.class));

        service = new DocumentService(documentRepository, userRepository, fileStore, encryption,
                sessionKeyStore, totpService, backupService, publisher, new MasterKeyLock());
    }

    private static byte[] pdf(String body) {
        return ("%PDF-1.7\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    private DocumentSummaryDto uploadPdf(String title, String body) {
        return service.upload(new MockMultipartFile("file", "scan.pdf", "application/pdf", pdf(body)), title, "alice");
    }

    private List<AuditAction> auditActions() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().map(e -> ((AuditEvent) e).action()).toList();
    }

    private List<Path> filesUnder(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).toList();
        }
    }

    // ---- upload / open ----

    @Test
    void uploadThenViewRoundTripsTheContent() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);

        DocumentService.DocumentContent content = service.openForView(created.getId(), "123456", "alice");

        assertThat(content.data()).isEqualTo(pdf(MARKER));
        assertThat(content.mimeType()).isEqualTo("application/pdf");
        assertThat(created.getTitle()).isEqualTo(TITLE);
        assertThat(created.getSizeBytes()).isEqualTo(pdf(MARKER).length);
        assertThat(created.isFileMissing()).isFalse();
    }

    @Test
    void downloadReturnsTheTitleToo() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);

        DocumentService.DocumentContent content = service.openForDownload(created.getId(), "123456", "alice");

        assertThat(content.title()).isEqualTo(TITLE);
        assertThat(content.data()).isEqualTo(pdf(MARKER));
    }

    @Test
    void titleColumnAndFileHoldNeitherTitleNorContentBytes() throws Exception {
        uploadPdf(TITLE, MARKER);

        Document row = rows.get(1L);
        assertThat(new String(row.getTitleEncrypted(), StandardCharsets.ISO_8859_1)).doesNotContain(TITLE);
        assertThat(row.getMimeType()).isEqualTo("application/pdf");
        assertThat(row.getFileId()).matches("^[0-9a-f]{32}$");
        // No plaintext anywhere under the data dir, the backup dir or the temp dir.
        for (Path file : filesUnder(tmp)) {
            String content = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            assertThat(content).doesNotContain(MARKER).doesNotContain(TITLE).doesNotContain("%PDF-");
        }
        assertThat(filesUnder(dataDir)).extracting(p -> p.getFileName().toString())
                .containsExactly(row.getFileId() + ".kvdoc");
    }

    @Test
    void uploadRejectsUnsupportedContentWithoutWritingAnything() throws Exception {
        MockMultipartFile svg = new MockMultipartFile("file", "x.svg", "image/svg+xml",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(svg, "T", "alice")).isInstanceOf(UnsupportedDocumentTypeException.class);

        assertThat(filesUnder(dataDir)).isEmpty();
        verify(documentRepository, never()).save(any());
    }

    @Test
    void uploadTrustsMagicBytesNotTheClientContentType() {
        MockMultipartFile liar = new MockMultipartFile("file", "photo.png", "image/png", pdf("x"));

        DocumentSummaryDto created = service.upload(liar, "T", "alice");

        assertThat(created.getMimeType()).isEqualTo("application/pdf");
    }

    @Test
    void uploadRejectsEmptyFileAndBadTitles() {
        MockMultipartFile empty = new MockMultipartFile("file", "x.pdf", "application/pdf", new byte[0]);
        MockMultipartFile ok = new MockMultipartFile("file", "x.pdf", "application/pdf", pdf("x"));

        assertThatThrownBy(() -> service.upload(empty, "T", "alice")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.upload(ok, "   ", "alice")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.upload(ok, null, "alice")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.upload(ok, "x".repeat(201), "alice")).isInstanceOf(IllegalArgumentException.class);
        verify(documentRepository, never()).save(any());
    }

    @Test
    void failedInsertDeletesTheKvdoc() throws Exception {
        when(documentRepository.save(any(Document.class))).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> uploadPdf(TITLE, MARKER)).isInstanceOf(IllegalStateException.class);

        assertThat(filesUnder(dataDir)).isEmpty();
        assertThat(auditActions()).isEmpty();
    }

    // ---- rename ----

    @Test
    void renameChangesTheTitleAndLeavesTheKvdocIdentical() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Document row = rows.get(created.getId());
        Path kvdoc = fileStore.path(row.getFileId());
        byte[] before = Files.readAllBytes(kvdoc);
        FileTime mtime = Files.getLastModifiedTime(kvdoc);
        byte[] oldTitleBlob = row.getTitleEncrypted().clone();
        byte[] oldDekBlob = row.getDekEncrypted().clone();

        DocumentSummaryDto renamed = service.rename(created.getId(), new UpdateDocumentRequest("  New title "), "alice");

        assertThat(renamed.getTitle()).isEqualTo("New title");
        assertThat(service.list("alice").get(0).getTitle()).isEqualTo("New title");
        assertThat(Files.readAllBytes(kvdoc)).isEqualTo(before);
        assertThat(Files.getLastModifiedTime(kvdoc)).isEqualTo(mtime);
        assertThat(row.getTitleEncrypted()).isNotEqualTo(oldTitleBlob);
        assertThat(row.getDekEncrypted()).isEqualTo(oldDekBlob);
        assertThat(service.openForView(created.getId(), "123456", "alice").data()).isEqualTo(pdf(MARKER));
    }

    @Test
    void renameIsATargetedUpdateAndNeverSavesTheWholeEntity() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        clearInvocations(documentRepository);

        service.rename(created.getId(), new UpdateDocumentRequest("New"), "alice");

        verify(documentRepository).updateTitle(eq(created.getId()), eq(1L), any(), any());
        verify(documentRepository, never()).save(any());
    }

    @Test
    void renameOfARowDeletedMeanwhileIsNotFound() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        when(documentRepository.updateTitle(anyLong(), anyLong(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.rename(created.getId(), new UpdateDocumentRequest("New"), "alice"))
                .isInstanceOf(DocumentNotFoundException.class);
    }

    // ---- list ----

    @Test
    void listFlagsARowWhoseKeyCannotBeDecryptedInsteadOfFailingTheWholeList() {
        DocumentSummaryDto good = uploadPdf("good", "a");
        DocumentSummaryDto bad = uploadPdf("bad", "b");
        rows.get(bad.getId()).setDekEncrypted(new byte[40]); // garbage: GCM tag check fails
        rows.get(good.getId()).setUpdatedAt(LocalDateTime.now().minusDays(1));

        List<DocumentSummaryDto> list = service.list("alice");

        assertThat(list).hasSize(2);
        assertThat(list).extracting(DocumentSummaryDto::getId).containsExactly(bad.getId(), good.getId());
        assertThat(list.get(0).isUnreadable()).isTrue();
        assertThat(list.get(0).getTitle()).isEqualTo("(unreadable document)");
        assertThat(list.get(1).isUnreadable()).isFalse();
        assertThat(list.get(1).getTitle()).isEqualTo("good");
    }

    @Test
    void listFlagsARowWhoseTitleCannotBeDecrypted() {
        DocumentSummaryDto bad = uploadPdf("bad", "b");
        rows.get(bad.getId()).setTitleEncrypted(new byte[40]);

        assertThat(service.list("alice")).singleElement().satisfies(d -> assertThat(d.isUnreadable()).isTrue());
    }

    @Test
    void listIsNewestFirstDecryptsTitlesAndFlagsMissingFiles() throws Exception {
        DocumentSummaryDto first = uploadPdf("first", "a");
        DocumentSummaryDto second = uploadPdf("second", "b");
        rows.get(first.getId()).setUpdatedAt(LocalDateTime.now().minusDays(1));
        Files.delete(fileStore.path(rows.get(first.getId()).getFileId()));

        List<DocumentSummaryDto> list = service.list("alice");

        assertThat(list).extracting(DocumentSummaryDto::getTitle).containsExactly("second", "first");
        assertThat(list).extracting(DocumentSummaryDto::isFileMissing).containsExactly(false, true);
        assertThat(second.getId()).isNotEqualTo(first.getId());
    }

    @Test
    void listOnlyShowsTheCallersDocuments() {
        uploadPdf("alice doc", "a");

        assertThat(service.list("bob")).isEmpty();
    }

    // ---- delete ----

    @Test
    void deleteRemovesTheRowBeforeTheFile() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Path kvdoc = fileStore.path(rows.get(created.getId()).getFileId());
        doAnswer(inv -> {
            // At the moment the row goes, the file must still be there.
            assertThat(kvdoc).exists();
            rows.remove(created.getId());
            return null;
        }).when(documentRepository).delete(any(Document.class));

        service.delete(created.getId(), "alice");

        assertThat(rows).isEmpty();
        assertThat(kvdoc).doesNotExist();
        assertThat(auditActions()).contains(AuditAction.DOCUMENT_DELETED);
    }

    @Test
    void deleteStillSucceedsWhenTheFileIsAlreadyGone() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Files.delete(fileStore.path(rows.get(created.getId()).getFileId()));

        service.delete(created.getId(), "alice");

        assertThat(rows).isEmpty();
    }

    // ---- ownership / TOTP ----

    @Test
    void otherUsersDocumentIsNotFoundForEveryOperation() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Long id = created.getId();

        assertThatThrownBy(() -> service.openForView(id, "123456", "bob")).isInstanceOf(DocumentNotFoundException.class);
        assertThatThrownBy(() -> service.openForDownload(id, "123456", "bob")).isInstanceOf(DocumentNotFoundException.class);
        assertThatThrownBy(() -> service.rename(id, new UpdateDocumentRequest("x"), "bob")).isInstanceOf(DocumentNotFoundException.class);
        assertThatThrownBy(() -> service.delete(id, "bob")).isInstanceOf(DocumentNotFoundException.class);
        assertThatThrownBy(() -> service.restore(id, "bob")).isInstanceOf(DocumentNotFoundException.class);
        assertThat(rows).hasSize(1);
        verify(totpService, never()).isValidCode(any(), eq("bob"));
    }

    @Test
    void wrongTotpCodeIsRejectedAndNothingIsAudited() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        when(totpService.isValidCode("000000", "alice")).thenReturn(false);
        clearInvocations(publisher);

        assertThatThrownBy(() -> service.openForView(created.getId(), "000000", "alice")).isInstanceOf(InvalidOtpException.class);
        assertThatThrownBy(() -> service.openForDownload(created.getId(), "000000", "alice")).isInstanceOf(InvalidOtpException.class);

        assertThat(auditActions()).isEmpty();
    }

    @Test
    void missingFileIsReportedWithoutConsultingTotp() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Files.delete(fileStore.path(rows.get(created.getId()).getFileId()));
        clearInvocations(totpService);

        assertThatThrownBy(() -> service.openForView(created.getId(), "123456", "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DOCUMENT_FILE_MISSING"));
        assertThatThrownBy(() -> service.openForDownload(created.getId(), "123456", "alice"))
                .isInstanceOf(DocumentFileException.class);

        verifyNoInteractions(totpService);
    }

    @Test
    void tamperedFileIsReportedAsCorrupt() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Path kvdoc = fileStore.path(rows.get(created.getId()).getFileId());
        byte[] bytes = Files.readAllBytes(kvdoc);
        bytes[bytes.length / 2] ^= 0x55;
        Files.write(kvdoc, bytes);

        assertThatThrownBy(() -> service.openForView(created.getId(), "123456", "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DOCUMENT_FILE_CORRUPT"));
    }

    @Test
    void truncatedFileIsReportedAsCorrupt() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Files.write(fileStore.path(rows.get(created.getId()).getFileId()), new byte[3]);

        assertThatThrownBy(() -> service.openForView(created.getId(), "123456", "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DOCUMENT_FILE_CORRUPT"));
    }

    // ---- audit ----

    @Test
    void everyOperationPublishesItsAuditEventAndNothingMore() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        service.openForView(created.getId(), "123456", "alice");
        service.openForDownload(created.getId(), "123456", "alice");
        service.rename(created.getId(), new UpdateDocumentRequest("renamed"), "alice");
        service.delete(created.getId(), "alice");

        assertThat(auditActions()).containsExactly(AuditAction.DOCUMENT_UPLOADED, AuditAction.DOCUMENT_VIEWED,
                AuditAction.DOCUMENT_DOWNLOADED, AuditAction.DOCUMENT_DELETED);
    }

    // ---- zeroing ----

    @Test
    void uploadZeroesTheDekAndThePlaintextCopy() {
        uploadPdf(TITLE, MARKER);

        assertThat(encryption.generatedDeks).hasSize(1);
        assertThat(encryption.generatedDeks.get(0)).containsOnly((byte) 0);
    }

    @Test
    void openZeroesTheUnwrappedDekAndTheTitleBytesButNotTheReturnedContent() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        encryption.decrypted.clear();

        DocumentService.DocumentContent content = service.openForDownload(created.getId(), "123456", "alice");

        // decrypt calls, in order: unwrap DEK, decrypt file, decrypt title
        assertThat(encryption.decrypted).hasSize(3);
        assertThat(encryption.decrypted.get(0)).containsOnly((byte) 0);
        assertThat(encryption.decrypted.get(2)).containsOnly((byte) 0);
        assertThat(content.data()).isEqualTo(pdf(MARKER));
    }

    @Test
    void listZeroesEveryUnwrappedDekAndTitle() {
        uploadPdf("one", "a");
        uploadPdf("two", "b");
        encryption.decrypted.clear();

        service.list("alice");

        assertThat(encryption.decrypted).hasSize(4);
        assertThat(encryption.decrypted).allSatisfy(a -> assertThat(a).containsOnly((byte) 0));
    }

    // ---- restore ----

    private Path mirrorFile(Document row) {
        return BackupService.mirrorDir(backupDest).resolve(row.getFileId() + ".kvdoc");
    }

    private Document uploadAndMirrorThenLoseTheFile() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Document row = rows.get(created.getId());
        Files.createDirectories(BackupService.mirrorDir(backupDest));
        Files.copy(fileStore.path(row.getFileId()), mirrorFile(row));
        Files.delete(fileStore.path(row.getFileId()));
        when(backupService.getDestination()).thenReturn(backupDest.toString());
        return row;
    }

    @Test
    void restoreBringsBackAGoodMirrorCopyWithoutNeedingTotp() throws Exception {
        Document row = uploadAndMirrorThenLoseTheFile();
        clearInvocations(totpService, publisher);

        service.restore(row.getId(), "alice");

        assertThat(fileStore.path(row.getFileId())).exists();
        assertThat(Files.readAllBytes(fileStore.path(row.getFileId()))).isEqualTo(Files.readAllBytes(mirrorFile(row)));
        assertThat(service.openForView(row.getId(), "123456", "alice").data()).isEqualTo(pdf(MARKER));
        assertThat(filesUnder(dataDir)).extracting(p -> p.getFileName().toString()).noneMatch(n -> n.endsWith(".tmp"));
        verify(totpService, times(1)).isValidCode(any(), any()); // only the verifying openForView above
        assertThat(auditActions()).containsExactly(AuditAction.DOCUMENT_RESTORED, AuditAction.DOCUMENT_VIEWED);
    }

    @Test
    void restoreRefusesATamperedMirrorCopyAndLeavesNoFile() throws Exception {
        Document row = uploadAndMirrorThenLoseTheFile();
        byte[] bytes = Files.readAllBytes(mirrorFile(row));
        bytes[bytes.length - 1] ^= 0x01;
        Files.write(mirrorFile(row), bytes);

        assertThatThrownBy(() -> service.restore(row.getId(), "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("BACKUP_COPY_CORRUPT"));

        assertThat(fileStore.path(row.getFileId())).doesNotExist();
        assertThat(filesUnder(dataDir)).isEmpty();
        assertThat(auditActions()).containsExactly(AuditAction.DOCUMENT_UPLOADED);
    }

    @Test
    void restoreWithoutADestinationOrWithoutACopyIsReported() throws Exception {
        Document row = uploadAndMirrorThenLoseTheFile();

        when(backupService.getDestination()).thenReturn(null);
        assertThatThrownBy(() -> service.restore(row.getId(), "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NO_BACKUP_DESTINATION"));

        when(backupService.getDestination()).thenReturn(tmp.resolve("not-there").toString());
        assertThatThrownBy(() -> service.restore(row.getId(), "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NO_BACKUP_DESTINATION"));

        when(backupService.getDestination()).thenReturn(backupDest.toString());
        Files.delete(mirrorFile(row));
        assertThatThrownBy(() -> service.restore(row.getId(), "alice"))
                .isInstanceOfSatisfying(DocumentFileException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NOT_IN_BACKUP"));
    }

    @Test
    void restoreOfADocumentWhoseFileIsPresentIsANoOp() {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        clearInvocations(publisher);

        service.restore(created.getId(), "alice");

        assertThat(auditActions()).isEmpty();
        verifyNoInteractions(backupService);
    }

    // ---- reconcile ----

    @Test
    void reconcileDeletesTempFilesQuarantinesOldOrphansAndKeepsEverythingElse() throws Exception {
        DocumentSummaryDto kept = uploadPdf(TITLE, MARKER);
        Path keptFile = fileStore.path(rows.get(kept.getId()).getFileId());

        Path docs = fileStore.documentsDir();
        String oldOrphan = fileStore.newFileId();
        String newOrphan = fileStore.newFileId();
        fileStore.write(oldOrphan, new byte[]{1});
        fileStore.write(newOrphan, new byte[]{2});
        Files.setLastModifiedTime(fileStore.path(oldOrphan), FileTime.from(Instant.now().minusSeconds(3600)));
        Path staleTemp = docs.resolve(fileStore.newFileId() + ".kvdoc.tmp");
        Files.writeString(staleTemp, "half");
        Files.setLastModifiedTime(staleTemp, FileTime.from(Instant.now().minusSeconds(3600)));
        Files.writeString(docs.resolve("notes.txt"), "keep me");
        Files.writeString(docs.resolve("UPPER0123456789ABCDEF0123456789AB.kvdoc"), "keep me too");

        DocumentService.ReconcileResult result = service.reconcile(Instant.now().minusSeconds(60));

        assertThat(result.tempFilesDeleted()).isEqualTo(1);
        assertThat(result.orphansQuarantined()).isEqualTo(1);
        assertThat(result.rowsMissingFile()).isZero();
        assertThat(fileStore.path(oldOrphan)).doesNotExist();
        assertThat(docs.resolve("orphaned/" + oldOrphan + ".kvdoc")).exists();
        assertThat(fileStore.path(newOrphan)).exists();   // newer than the JVM start: maybe mid-upload
        assertThat(keptFile).exists();
        assertThat(docs.resolve("notes.txt")).exists();
        assertThat(docs.resolve("UPPER0123456789ABCDEF0123456789AB.kvdoc")).exists();
    }

    @Test
    void reconcileLeavesATempFileNewerThanTheJvmStartBecauseAnUploadMayBeWritingIt() throws Exception {
        Path docs = Files.createDirectories(fileStore.documentsDir());
        Path inFlight = docs.resolve(fileStore.newFileId() + ".kvdoc.tmp");
        Files.writeString(inFlight, "being written");

        DocumentService.ReconcileResult result = service.reconcile(Instant.now().minusSeconds(60));

        assertThat(result.tempFilesDeleted()).isZero();
        assertThat(inFlight).exists();
    }

    @Test
    void reconcileCountsRowsWhoseFileIsMissingAndDeletesNothingForThem() throws Exception {
        DocumentSummaryDto created = uploadPdf(TITLE, MARKER);
        Files.delete(fileStore.path(rows.get(created.getId()).getFileId()));

        DocumentService.ReconcileResult result = service.reconcile(Instant.now());

        assertThat(result.rowsMissingFile()).isEqualTo(1);
        assertThat(rows).hasSize(1);
    }

    @Test
    void reconcileOnAnEmptyDataDirDoesNothing() throws Exception {
        assertThat(service.reconcile(Instant.now())).isEqualTo(new DocumentService.ReconcileResult(0, 0, 0));
    }

    @Test
    void reconcileOnStartupSwallowsFailures() {
        when(documentRepository.findAllFileIds()).thenThrow(new IllegalStateException("db not ready"));

        service.reconcileOnStartup();   // must not throw
    }
}
