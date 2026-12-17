package com.kavach.credential;

import com.kavach.auth.AuthService;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.dto.CredentialSummaryDto;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.exception.VaultUpgradeException;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The failure paths of the item-text conversion, on the real database: a failure part-way
 * leaves every held row as it was and the login answers 503; a row whose key is damaged stays
 * held; a colliding title stays held. The "pending" state is built by moving finished items
 * back into credential_plain, which is exactly how migration 014 leaves an upgraded vault.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ItemTextConversionFailureTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired AuthService authService;
    @Autowired CredentialService credentialService;
    @Autowired ItemTextConversion conversion;
    @Autowired SessionKeyStore sessionKeyStore;
    @Autowired VaultUserRepository userRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired DocumentRepository documentRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        wipe();
        authService.register(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD));
        authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");
    }

    @AfterEach
    void tearDown() {
        conversion.failAfterRows(-1);
        wipe();
    }

    private void wipe() {
        sessionKeyStore.clear();
        documentRepository.deleteAllInBatch();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    private long create(String title, String username) {
        return credentialService.create(
                new CreateCredentialRequest(title, username, "pw-" + title, "https://" + title, "notes " + title,
                        List.of("t-" + title)), "alice").getId();
    }

    /**
     * Turns the finished items into what migration 014 leaves behind: their text in
     * credential_plain, no blob, no MAC, no title key. Then locks the vault.
     */
    private void makePending() {
        for (CredentialSummaryDto item : credentialService.list("alice")) {
            jdbc.update("INSERT INTO credential_plain (credential_id, purpose, username, url, notes, tags) "
                            + "VALUES (?, ?, ?, ?, ?, ?)", item.getId(), item.getPurpose(), item.getUsername(),
                    item.getUrl(), item.getNotes(), String.join(",", item.getTags()));
        }
        jdbc.update("UPDATE credential SET details_encrypted = NULL, title_mac = NULL");
        jdbc.update("UPDATE vault_user SET title_key_encrypted = NULL");
        sessionKeyStore.clear();
        auditLogRepository.deleteAllInBatch();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private String loginBody() throws Exception {
        return objectMapper.writeValueAsString(new LoginRequest("alice", VALID_PASSWORD));
    }

    @Test
    void aFailurePartWay_changesNothing_answers503_andTheNextLoginSucceeds() throws Exception {
        create("Gmail", "u1");
        create("GitHub", "u2");
        create("Bank", "u3");
        makePending();
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM credential_plain WHERE purpose = 'Gmail'");

        conversion.failAfterRows(2);
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(loginBody()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.detail").value("Kavach could not finish encrypting this vault's item "
                        + "names. Nothing was changed. Try again; details are in logs/kavach.log."));

        // Everything is exactly as it was: all rows held, nothing half-converted, no key made.
        assertThat(count("credential_plain")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM credential WHERE details_encrypted IS NOT NULL "
                + "OR title_mac IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForMap("SELECT * FROM credential_plain WHERE purpose = 'Gmail'")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT title_key_encrypted IS NULL FROM vault_user", Integer.class))
                .isEqualTo(1);
        // No session, and the right password was not counted as a failed attempt.
        assertThat(sessionKeyStore.isUnlocked()).isFalse();
        assertThat(auditLogRepository.count()).isZero();

        conversion.failAfterRows(-1);
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(loginBody()))
                .andExpect(status().isOk());
        assertThat(count("credential_plain")).isZero();
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getPurpose)
                .containsExactlyInAnyOrder("Gmail", "GitHub", "Bank");
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getUsername)
                .containsExactlyInAnyOrder("u1", "u2", "u3");
    }

    @Test
    void theServiceReportsAVaultUpgradeException_notAnInvalidPassword() {
        create("Gmail", "u1");
        makePending();
        conversion.failAfterRows(0);

        assertThatThrownBy(() -> authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1"))
                .isInstanceOf(VaultUpgradeException.class)
                .hasMessageContaining("Nothing was changed");
        assertThat(count("credential_plain")).isEqualTo(1);
    }

    @Test
    void aRowWhoseKeyIsDamaged_staysHeldAndListsPlain_theOthersConvert() {
        long good = create("Gmail", "u1");
        long damaged = create("Broken", "u2");
        makePending();
        jdbc.update("UPDATE credential SET dek_encrypted = ? WHERE id = ?", new byte[60], damaged);

        authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");

        assertThat(count("credential_plain")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT credential_id FROM credential_plain", Long.class)).isEqualTo(damaged);
        assertThat(jdbc.queryForObject("SELECT details_encrypted IS NOT NULL FROM credential WHERE id = ?",
                Integer.class, good)).isEqualTo(1);
        List<CredentialSummaryDto> items = credentialService.list("alice");
        assertThat(items).extracting(CredentialSummaryDto::getPurpose).containsExactlyInAnyOrder("Gmail", "Broken");
        assertThat(items.stream().filter(i -> i.getId() == damaged).findFirst().orElseThrow().getUsername())
                .isEqualTo("u2");

        // Deleting the item takes its held text with it.
        credentialService.delete(damaged, "alice");
        assertThat(count("credential_plain")).isZero();
    }

    @Test
    void aTitleThatCollidesWithAnotherHeldRow_staysHeld() {
        long first = create("Gmail", "u1");
        long second = create("Other", "u2");
        makePending();
        // Cannot happen in a v1.8.0 vault (its index forbade it), but must never lose or merge text.
        jdbc.update("UPDATE credential_plain SET purpose = 'Gmail' WHERE credential_id = ?", second);

        authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");

        assertThat(count("credential_plain")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT credential_id FROM credential_plain", Long.class)).isEqualTo(second);
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getId)
                .containsExactlyInAnyOrder(first, second);
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getPurpose)
                .containsExactlyInAnyOrder("Gmail", "Gmail");
    }

    @Test
    void anOrdinaryLoginWithNothingHeld_isANoOp() {
        create("Gmail", "u1");
        byte[] blob = jdbc.queryForObject("SELECT details_encrypted FROM credential", byte[].class);
        sessionKeyStore.clear();

        authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");

        assertThat(jdbc.queryForObject("SELECT details_encrypted FROM credential", byte[].class)).isEqualTo(blob);
        assertThat(userRepository.findByUsername("alice").orElseThrow().isPlaintextScrubbed()).isTrue();
    }

    @Test
    void aConvertedVault_isScrubbedAtTheSameUnlock() {
        create("Gmail", "u1");
        makePending();

        authService.login(new LoginRequest("alice", VALID_PASSWORD), "127.0.0.1");

        assertThat(userRepository.findByUsername("alice").orElseThrow().isPlaintextScrubbed()).isTrue();
    }
}
