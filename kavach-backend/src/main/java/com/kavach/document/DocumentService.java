package com.kavach.document;

import com.kavach.backup.BackupService;
import com.kavach.crypto.CryptoException;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.Lock;

/**
 * Encrypted documents. Each document has its own DEK (wrapped by the master key); the DEK
 * encrypts both the file content and the title.
 *
 * Write ordering (the database and the documents/ folder are two sources of truth, and the
 * Hikari pool has a single connection, so no method here holds a transaction across file I/O):
 *   upload: encrypt in memory, write the .kvdoc durably, then insert the row; if the insert
 *           fails the .kvdoc is deleted. A crash in between leaves an undecryptable orphan.
 *   delete: delete the row first (commit), then the file; a failed file delete is only logged.
 *   rename: database only; the .kvdoc is untouched.
 * Never log titles or filenames.
 */
@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    private static final int MAX_TITLE_LENGTH = 200;
    private static final String UNREADABLE_TITLE = "(unreadable document)";

    /** Decrypted content handed to the controller, which must zero {@code data} after writing it. */
    public record DocumentContent(byte[] data, String mimeType, String title) {}

    /** What startup reconciliation did; returned for tests and logged. */
    public record ReconcileResult(int tempFilesDeleted, int orphansQuarantined, int rowsMissingFile) {}

    private final DocumentRepository documentRepository;
    private final VaultUserRepository userRepository;
    private final DocumentFileStore fileStore;
    private final EncryptionService encryptionService;
    private final SessionKeyStore sessionKeyStore;
    private final TotpService totpService;
    private final BackupService backupService;
    private final ApplicationEventPublisher eventPublisher;
    private final MasterKeyLock masterKeyLock;

    public DocumentService(DocumentRepository documentRepository,
                           VaultUserRepository userRepository,
                           DocumentFileStore fileStore,
                           EncryptionService encryptionService,
                           SessionKeyStore sessionKeyStore,
                           TotpService totpService,
                           BackupService backupService,
                           ApplicationEventPublisher eventPublisher,
                           MasterKeyLock masterKeyLock) {
        this.masterKeyLock = masterKeyLock;
        this.documentRepository = documentRepository;
        this.userRepository = userRepository;
        this.fileStore = fileStore;
        this.encryptionService = encryptionService;
        this.sessionKeyStore = sessionKeyStore;
        this.totpService = totpService;
        this.backupService = backupService;
        this.eventPublisher = eventPublisher;
    }

    public List<DocumentSummaryDto> list(String username) {
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();
        List<DocumentSummaryDto> result = new ArrayList<>();
        for (Document document : documentRepository.findByUserIdOrderByUpdatedAtDesc(user.getId())) {
            boolean fileMissing = !fileStore.exists(document.getFileId());
            byte[] dek = null;
            try {
                dek = encryptionService.decrypt(document.getDekEncrypted(), masterKey);
                String title = decryptTitle(document, encryptionService.bytesToKey(dek));
                result.add(toDto(document, title, fileMissing, false));
            } catch (CryptoException | IllegalArgumentException e) {
                // Never log the title or key material, only the id.
                log.warn("Document {} cannot be decrypted; listing it as unreadable", document.getId());
                result.add(toDto(document, UNREADABLE_TITLE, fileMissing, true));
            } finally {
                if (dek != null) Arrays.fill(dek, (byte) 0);
            }
        }
        return result;
    }

    public DocumentSummaryDto upload(MultipartFile file, String title, String username) {
        String cleanTitle = requireTitle(title);
        VaultUser user = loadUser(username);

        byte[] plaintext;
        try {
            plaintext = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the uploaded file", e);
        }
        byte[] dek = null;
        byte[] titleBytes = null;
        String fileId = null;
        // Held from fetching the master key until the row is saved, so a master password
        // change cannot slip in between and leave a DEK wrapped under the old key.
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            if (plaintext.length == 0) {
                throw new IllegalArgumentException("The uploaded file is empty");
            }
            DocumentType type = DocumentType.sniff(plaintext).orElseThrow(UnsupportedDocumentTypeException::new);
            long size = plaintext.length;

            SecretKey masterKey = sessionKeyStore.getKey();
            dek = encryptionService.generateDek();
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] encryptedFile = encryptionService.encrypt(plaintext, dekKey);
            titleBytes = cleanTitle.getBytes(StandardCharsets.UTF_8);
            byte[] encryptedTitle = encryptionService.encrypt(titleBytes, dekKey);
            byte[] dekEncrypted = encryptionService.encrypt(dek, masterKey);

            fileId = fileStore.newFileId();
            try {
                fileStore.write(fileId, encryptedFile);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not store the document", e);
            }

            LocalDateTime now = LocalDateTime.now();
            Document saved;
            try {
                saved = documentRepository.save(Document.builder()
                        .user(user)
                        .titleEncrypted(encryptedTitle)
                        .mimeType(type.mimeType())
                        .sizeBytes(size)
                        .fileId(fileId)
                        .dekEncrypted(dekEncrypted)
                        .createdAt(now)
                        .updatedAt(now)
                        .build());
            } catch (RuntimeException e) {
                deleteFileQuietly(fileId);
                throw e;
            }
            eventPublisher.publishEvent(new AuditEvent(user, AuditAction.DOCUMENT_UPLOADED, null));
            return toDto(saved, cleanTitle, false, false);
        } finally {
            keyLock.unlock();
            Arrays.fill(plaintext, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (titleBytes != null) Arrays.fill(titleBytes, (byte) 0);
        }
    }

    public DocumentSummaryDto rename(Long id, UpdateDocumentRequest request, String username) {
        String cleanTitle = requireTitle(request.getTitle());
        VaultUser user = loadUser(username);

        // Read lock from before the lookup until the update is committed (see upload).
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            Document document = findOwned(id, user);
            SecretKey masterKey = sessionKeyStore.getKey();

            byte[] dek = encryptionService.decrypt(document.getDekEncrypted(), masterKey);
            byte[] titleBytes = cleanTitle.getBytes(StandardCharsets.UTF_8);
            byte[] encryptedTitle;
            try {
                encryptedTitle = encryptionService.encrypt(titleBytes, encryptionService.bytesToKey(dek));
            } finally {
                Arrays.fill(dek, (byte) 0);
                Arrays.fill(titleBytes, (byte) 0);
            }
            LocalDateTime now = LocalDateTime.now();
            // Targeted update: only title and updated_at, never the wrapped DEK.
            if (documentRepository.updateTitle(id, user.getId(), encryptedTitle, now) == 0) {
                throw new DocumentNotFoundException(id);
            }
            document.setUpdatedAt(now);
            return toDto(document, cleanTitle, !fileStore.exists(document.getFileId()), false);
        } finally {
            keyLock.unlock();
        }
    }

    public void delete(Long id, String username) {
        VaultUser user = loadUser(username);
        Document document = findOwned(id, user);
        documentRepository.delete(document);
        deleteFileQuietly(document.getFileId());
        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.DOCUMENT_DELETED, null));
    }

    /** Decrypts the document for in-app viewing (code gate: TOTP). */
    public DocumentContent openForView(Long id, String otp, String username) {
        return open(id, otp, username, AuditAction.DOCUMENT_VIEWED, false);
    }

    /** Decrypts the document for download (separate TOTP code); also returns the title. */
    public DocumentContent openForDownload(Long id, String otp, String username) {
        return open(id, otp, username, AuditAction.DOCUMENT_DOWNLOADED, true);
    }

    private DocumentContent open(Long id, String otp, String username, AuditAction action, boolean withTitle) {
        VaultUser user = loadUser(username);
        Document document = findOwned(id, user);

        // File check first: a document whose file is gone cannot be opened, so do not spend
        // the user's TOTP code on it.
        if (!fileStore.exists(document.getFileId())) {
            throw fileMissing();
        }
        if (!totpService.isValidCode(otp, username)) {
            throw new InvalidOtpException();
        }

        SecretKey masterKey = sessionKeyStore.getKey();
        byte[] dek = encryptionService.decrypt(document.getDekEncrypted(), masterKey);
        byte[] plaintext = null;
        boolean success = false;
        try {
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] ciphertext;
            try {
                ciphertext = fileStore.read(document.getFileId());
            } catch (NoSuchFileException e) {
                throw fileMissing();
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read the document", e);
            }
            try {
                plaintext = encryptionService.decrypt(ciphertext, dekKey);
            } catch (CryptoException | IllegalArgumentException e) {
                throw new DocumentFileException(DocumentFileException.FILE_CORRUPT,
                        "The document file is damaged and cannot be decrypted.");
            }
            String title = withTitle ? decryptTitle(document, dekKey) : null;
            eventPublisher.publishEvent(new AuditEvent(user, action, null));
            success = true;
            return new DocumentContent(plaintext, document.getMimeType(), title);
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (!success && plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Restores one document's .kvdoc from the backup mirror. No plaintext is returned, so the
     * JWT alone is enough. The mirror copy is verified by decrypting it with the row's DEK
     * before it is moved into place.
     */
    public void restore(Long id, String username) {
        VaultUser user = loadUser(username);
        Document document = findOwned(id, user);
        if (fileStore.exists(document.getFileId())) {
            return;
        }

        String destination;
        try {
            destination = backupService.getDestination();
        } catch (IOException e) {
            destination = null;
        }
        if (destination == null || !Files.isDirectory(Path.of(destination))) {
            throw new DocumentFileException(DocumentFileException.NO_BACKUP_DESTINATION,
                    "No backup destination is available.");
        }
        Path mirrorFile = BackupService.mirrorDir(backupService.effectiveFolder(Path.of(destination))).resolve(document.getFileId() + DocumentFileStore.EXTENSION);
        if (!Files.isRegularFile(mirrorFile)) {
            throw new DocumentFileException(DocumentFileException.NOT_IN_BACKUP,
                    "This document is not in the backup destination.");
        }

        SecretKey masterKey = sessionKeyStore.getKey();
        byte[] dek = encryptionService.decrypt(document.getDekEncrypted(), masterKey);
        try {
            byte[] copy;
            try {
                copy = Files.readAllBytes(mirrorFile);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read the backup copy", e);
            }
            byte[] verified;
            try {
                verified = encryptionService.decrypt(copy, encryptionService.bytesToKey(dek));
            } catch (CryptoException | IllegalArgumentException e) {
                throw new DocumentFileException(DocumentFileException.BACKUP_COPY_CORRUPT,
                        "The backup copy of this document is damaged.");
            }
            Arrays.fill(verified, (byte) 0);
            try {
                fileStore.write(document.getFileId(), copy);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not restore the document", e);
            }
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.DOCUMENT_RESTORED, null));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOnStartup() {
        try {
            Instant jvmStart = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
            ReconcileResult r = reconcile(jvmStart);
            if (r.tempFilesDeleted() > 0 || r.orphansQuarantined() > 0 || r.rowsMissingFile() > 0) {
                log.warn("Document reconciliation: {} temp file(s) removed, {} orphan(s) quarantined, "
                                + "{} document(s) with a missing file",
                        r.tempFilesDeleted(), r.orphansQuarantined(), r.rowsMissingFile());
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Document reconciliation skipped: {}", e.getMessage());
        }
    }

    /**
     * Deletes leftover .tmp files that predate {@code startedAt}, moves .kvdoc files that no row references (and that predate
     * {@code startedAt}) to documents/orphaned/ - never deletes them, because a wrong or older
     * database would otherwise wipe files another database can still decrypt - and counts rows
     * whose file is missing.
     */
    public ReconcileResult reconcile(Instant startedAt) throws IOException {
        int temps = fileStore.deleteTempFiles(startedAt.toEpochMilli());
        Set<String> referenced = new HashSet<>(documentRepository.findAllFileIds());

        int quarantined = 0;
        for (String fileId : fileStore.listFileIds()) {
            if (referenced.contains(fileId)) {
                continue;
            }
            try {
                // A file newer than this JVM may be an upload between its file write and row insert.
                if (fileStore.lastModifiedMillis(fileId) >= startedAt.toEpochMilli()) {
                    continue;
                }
                fileStore.quarantine(fileId);
                quarantined++;
            } catch (IOException e) {
                log.warn("Could not quarantine orphaned document file {}: {}", fileId, e.getMessage());
            }
        }

        int missing = 0;
        for (String fileId : referenced) {
            if (!fileStore.exists(fileId)) {
                missing++;
            }
        }
        return new ReconcileResult(temps, quarantined, missing);
    }

    private DocumentSummaryDto toDto(Document document, String title, boolean fileMissing, boolean unreadable) {
        return DocumentSummaryDto.builder()
                .id(document.getId())
                .title(title)
                .mimeType(document.getMimeType())
                .sizeBytes(document.getSizeBytes())
                .createdAt(document.getCreatedAt())
                .updatedAt(document.getUpdatedAt())
                .fileMissing(fileMissing)
                .unreadable(unreadable)
                .build();
    }

    private String decryptTitle(Document document, SecretKey dekKey) {
        byte[] titleBytes = encryptionService.decrypt(document.getTitleEncrypted(), dekKey);
        try {
            return new String(titleBytes, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(titleBytes, (byte) 0);
        }
    }

    private static String requireTitle(String title) {
        String clean = title == null ? "" : title.strip();
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Title is required");
        }
        if (clean.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("Title must be at most " + MAX_TITLE_LENGTH + " characters");
        }
        return clean;
    }

    private static DocumentFileException fileMissing() {
        return new DocumentFileException(DocumentFileException.FILE_MISSING,
                "The encrypted file for this document is missing.");
    }

    private void deleteFileQuietly(String fileId) {
        try {
            fileStore.delete(fileId);
        } catch (IOException e) {
            log.warn("Could not delete document file {}: {}", fileId, e.getMessage());
        }
    }

    private VaultUser loadUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + username));
    }

    private Document findOwned(Long id, VaultUser user) {
        return documentRepository.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> new DocumentNotFoundException(id));
    }
}
