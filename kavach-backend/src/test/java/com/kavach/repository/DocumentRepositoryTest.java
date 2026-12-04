package com.kavach.repository;

import com.kavach.config.DatabaseConfig;
import com.kavach.domain.Document;
import com.kavach.domain.VaultUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(DatabaseConfig.class)
@ActiveProfiles("test")
class DocumentRepositoryTest {

    @Autowired DocumentRepository documentRepository;
    @Autowired VaultUserRepository userRepository;
    @Autowired EntityManager entityManager;

    private VaultUser alice;
    private VaultUser bob;

    @BeforeEach
    void setUp() {
        entityManager.createNativeQuery("DELETE FROM document").executeUpdate();
        entityManager.createNativeQuery("DELETE FROM credential").executeUpdate();
        entityManager.createNativeQuery("DELETE FROM audit_log").executeUpdate();
        entityManager.createNativeQuery("DELETE FROM vault_user").executeUpdate();
        entityManager.flush();
        alice = userRepository.saveAndFlush(user("alice"));
        bob = userRepository.saveAndFlush(user("bob"));
    }

    private static VaultUser user(String name) {
        return VaultUser.builder().username(name).masterPasswordHash("$2a$12$dummyhash")
                .pbkdf2Salt(new byte[16]).email(name + "@kavach.local").createdAt(LocalDateTime.now()).build();
    }

    private static Document doc(VaultUser owner, String fileId, LocalDateTime updatedAt) {
        return Document.builder().user(owner).titleEncrypted(new byte[40]).mimeType("application/pdf")
                .sizeBytes(1234L).fileId(fileId).dekEncrypted(new byte[60])
                .createdAt(updatedAt).updatedAt(updatedAt).build();
    }

    @Test
    void saveAndReadBackAllColumns() {
        Document saved = documentRepository.saveAndFlush(doc(alice, "a".repeat(32), LocalDateTime.of(2026, 1, 2, 3, 4, 5)));
        entityManager.clear();

        Document found = documentRepository.findById(saved.getId()).orElseThrow();

        assertThat(found.getFileId()).isEqualTo("a".repeat(32));
        assertThat(found.getMimeType()).isEqualTo("application/pdf");
        assertThat(found.getSizeBytes()).isEqualTo(1234L);
        assertThat(found.getTitleEncrypted()).hasSize(40);
        assertThat(found.getDekEncrypted()).hasSize(60);
        assertThat(found.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 5));
    }

    @Test
    void findByUserIdIsNewestUpdatedFirstAndScopedToTheUser() {
        documentRepository.save(doc(alice, "1".repeat(32), LocalDateTime.of(2026, 1, 1, 0, 0)));
        documentRepository.save(doc(alice, "2".repeat(32), LocalDateTime.of(2026, 3, 1, 0, 0)));
        documentRepository.save(doc(alice, "3".repeat(32), LocalDateTime.of(2026, 2, 1, 0, 0)));
        documentRepository.save(doc(bob, "4".repeat(32), LocalDateTime.of(2026, 4, 1, 0, 0)));
        documentRepository.flush();

        List<Document> found = documentRepository.findByUserIdOrderByUpdatedAtDesc(alice.getId());

        assertThat(found).extracting(Document::getFileId).containsExactly("2".repeat(32), "3".repeat(32), "1".repeat(32));
    }

    @Test
    void findByIdAndUserIdDoesNotReturnAnotherUsersDocument() {
        Document d = documentRepository.saveAndFlush(doc(alice, "a".repeat(32), LocalDateTime.now()));

        assertThat(documentRepository.findByIdAndUserId(d.getId(), alice.getId())).isPresent();
        assertThat(documentRepository.findByIdAndUserId(d.getId(), bob.getId())).isEmpty();
    }

    @Test
    void findAllFileIdsReturnsEveryUsersFileIds() {
        documentRepository.save(doc(alice, "a".repeat(32), LocalDateTime.now()));
        documentRepository.save(doc(bob, "b".repeat(32), LocalDateTime.now()));
        documentRepository.flush();

        assertThat(documentRepository.findAllFileIds()).containsExactlyInAnyOrder("a".repeat(32), "b".repeat(32));
    }

    @Test
    void fileIdMustBeUnique() {
        documentRepository.saveAndFlush(doc(alice, "a".repeat(32), LocalDateTime.now()));

        assertThatThrownBy(() -> documentRepository.saveAndFlush(doc(bob, "a".repeat(32), LocalDateTime.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void foreignKeyRejectsAnUnknownUser() {
        VaultUser ghost = VaultUser.builder().id(9999L).username("ghost").build();

        assertThatThrownBy(() -> documentRepository.saveAndFlush(doc(ghost, "c".repeat(32), LocalDateTime.now())))
                .isInstanceOf(Exception.class);
    }
}
