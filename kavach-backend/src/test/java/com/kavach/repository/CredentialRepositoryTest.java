package com.kavach.repository;

import com.kavach.config.DatabaseConfig;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import jakarta.persistence.EntityManager;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(DatabaseConfig.class)
@ActiveProfiles("test")
class CredentialRepositoryTest {

    @Autowired
    CredentialRepository credentialRepository;

    @Autowired
    VaultUserRepository userRepository;

    @Autowired
    AuditLogRepository auditLogRepository;

    @Autowired
    EntityManager entityManager;

    private VaultUser user;

    @BeforeEach
    void setUp() {
        // FK order: credential and audit_log reference vault_user, so clear them first.
        entityManager.createNativeQuery("DELETE FROM credential").executeUpdate();
        entityManager.createNativeQuery("DELETE FROM audit_log").executeUpdate();
        entityManager.createNativeQuery("DELETE FROM vault_user").executeUpdate();
        entityManager.flush();
        user = userRepository.saveAndFlush(VaultUser.builder()
                .username("admin")
                .masterPasswordHash("$2a$12$dummyhash")
                .pbkdf2Salt(new byte[16])
                .email("admin@kavach.local")
                .createdAt(LocalDateTime.now())
                .build());
    }

    @Test
    void save_andFindAllByUser() {
        credentialRepository.save(buildCredential(user, mac(1)));
        credentialRepository.save(buildCredential(user, mac(2)));

        List<Credential> found = credentialRepository.findAllByUser(user);

        assertThat(found).hasSize(2);
        assertThat(found).extracting(c -> c.getTitleMac()[0])
                .containsExactlyInAnyOrder((byte) 1, (byte) 2);
    }

    @Test
    void duplicateTitleMac_forSameUser_throwsDataIntegrityViolation() {
        credentialRepository.saveAndFlush(buildCredential(user, mac(1)));

        assertThatThrownBy(() -> credentialRepository.saveAndFlush(buildCredential(user, mac(1))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rowsNotYetConverted_haveNoTitleMac_andDoNotCollide() {
        // Until ItemTextConversion has run, title_mac is NULL; SQLite treats NULLs as distinct.
        credentialRepository.saveAndFlush(buildCredential(user, null));
        credentialRepository.saveAndFlush(buildCredential(user, null));

        assertThat(credentialRepository.count()).isEqualTo(2);
    }

    @Test
    void sameTitleMac_forDifferentUsers_isAllowed() {
        VaultUser otherUser = userRepository.saveAndFlush(VaultUser.builder()
                .username("other")
                .masterPasswordHash("$2a$12$otherhash")
                .pbkdf2Salt(new byte[16])
                .email("other@kavach.local")
                .createdAt(LocalDateTime.now())
                .build());

        credentialRepository.saveAndFlush(buildCredential(user, mac(1)));
        credentialRepository.saveAndFlush(buildCredential(otherUser, mac(1)));

        assertThat(credentialRepository.count()).isEqualTo(2);
    }

    private static byte[] mac(int first) {
        byte[] mac = new byte[32];
        mac[0] = (byte) first;
        return mac;
    }

    private Credential buildCredential(VaultUser owner, byte[] titleMac) {
        return Credential.builder()
                .user(owner)
                .titleMac(titleMac)
                .credentialType("PASSWORD")
                .favourite(false)
                .encryptedPassword(new byte[]{1, 2, 3})
                .dekEncrypted(new byte[]{4, 5, 6})
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
    }
}
