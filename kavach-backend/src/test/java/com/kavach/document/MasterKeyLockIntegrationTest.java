package com.kavach.document;

import com.kavach.auth.AuthService;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.Document;
import com.kavach.dto.DocumentSummaryDto;
import com.kavach.dto.request.ChangePasswordRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.dto.request.UpdateDocumentRequest;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.FileSystemUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;

import static com.kavach.TestConstants.VALID_NEW_PASSWORD;
import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real beans and real crypto: master-key lock ordering and the targeted rename. */
@SpringBootTest
@ActiveProfiles("test")
class MasterKeyLockIntegrationTest {

    private static final byte[] PDF = "%PDF-1.7\nbody".getBytes(StandardCharsets.UTF_8);

    @Autowired AuthService authService;
    @Autowired DocumentService documentService;
    @Autowired DocumentRepository documentRepository;
    @Autowired DocumentFileStore fileStore;
    @Autowired VaultUserRepository userRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired SessionKeyStore sessionKeyStore;
    @Autowired EncryptionService encryption;
    @Autowired MasterKeyLock masterKeyLock;

    @BeforeEach
    void setUp() throws Exception {
        cleanUp();
        authService.register(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD));
        authService.login(new com.kavach.dto.request.LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");
    }

    @AfterEach
    void cleanUp() throws Exception {
        sessionKeyStore.clear();
        documentRepository.deleteAllInBatch();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
        FileSystemUtils.deleteRecursively(fileStore.documentsDir());
    }

    private DocumentSummaryDto upload(String title) {
        return documentService.upload(new MockMultipartFile("file", "a.pdf", "application/pdf", PDF.clone()),
                title, "alice");
    }

    private void changePassword() {
        authService.changePassword(new ChangePasswordRequest(VALID_PASSWORD, VALID_NEW_PASSWORD), "alice");
    }

    private void assertDekOpensUnderCurrentKey(long id) {
        Document row = documentRepository.findById(id).orElseThrow();
        byte[] dek = encryption.decrypt(row.getDekEncrypted(), sessionKeyStore.getKey());
        assertThat(dek).hasSize(32);
    }

    @Test
    void changePasswordWaitsForAnInFlightUploadWindowAndThenCompletes() throws Exception {
        Lock readLock = masterKeyLock.readLock();
        readLock.lock(); // stands in for an upload between key fetch and commit
        CompletableFuture<Void> change = CompletableFuture.runAsync(this::changePassword);
        try {
            assertThatThrownBy(() -> change.get(500, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
        } finally {
            readLock.unlock();
        }
        change.get(30, TimeUnit.SECONDS); // no deadlock: the writer takes the lock before a connection
    }

    @Test
    void uploadAfterAPasswordChangeUsesTheNewKey() {
        changePassword();

        DocumentSummaryDto created = upload("after");

        assertDekOpensUnderCurrentKey(created.getId());
    }

    @Test
    void uploadBeforeAPasswordChangeStillOpensAfterwards() {
        DocumentSummaryDto created = upload("before");

        changePassword();

        assertDekOpensUnderCurrentKey(created.getId());
        assertThat(documentService.list("alice")).singleElement()
                .satisfies(d -> assertThat(d.isUnreadable()).isFalse());
    }

    @Test
    void renameWithAStaleEntityDoesNotWriteBackTheOldWrappedDek() {
        DocumentSummaryDto created = upload("title");
        Document stale = documentRepository.findById(created.getId()).orElseThrow();
        byte[] staleDek = stale.getDekEncrypted().clone();

        changePassword(); // re-wraps the DEK; 'stale' still holds the old-key wrapping

        // What the old rename did: save the stale entity. The targeted update must not.
        documentRepository.updateTitle(stale.getId(), stale.getUser().getId(), new byte[]{1}, LocalDateTime.now());

        Document row = documentRepository.findById(created.getId()).orElseThrow();
        assertThat(row.getDekEncrypted()).isNotEqualTo(staleDek);
        assertDekOpensUnderCurrentKey(created.getId());
    }

    @Test
    void renameAfterAPasswordChangeStillDecryptsUnderTheNewKey() {
        DocumentSummaryDto created = upload("title");
        changePassword();

        documentService.rename(created.getId(), new UpdateDocumentRequest("renamed"), "alice");

        assertDekOpensUnderCurrentKey(created.getId());
        assertThat(documentService.list("alice")).extracting(DocumentSummaryDto::getTitle).containsExactly("renamed");
    }
}
