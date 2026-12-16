package com.kavach;

import com.kavach.auth.JwtService;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.Credential;
import com.kavach.dto.request.CreateNoteRequest;
import com.kavach.dto.request.ChangePasswordRequest;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.dto.request.RevealRequest;
import com.kavach.dto.request.TotpConfirmRequest;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.time.TimeProvider;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static com.kavach.TestConstants.VALID_NEW_PASSWORD;
import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real crypto, real TOTP codes, controllable clock: the whole vault survives a master password
 * change, and a TOTP code cannot be used twice.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VaultFlowEndToEndTest {

    private static final long START_SECONDS = 1_800_000_000L;

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired VaultUserRepository userRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired DocumentRepository documentRepository;
    @Autowired SessionKeyStore sessionKeyStore;
    @Autowired JwtService jwtService;
    @Autowired EncryptionService encryptionService;
    @Autowired KeyDerivationService keyDerivationService;
    @MockitoBean TimeProvider totpTimeProvider;

    @BeforeEach
    void setUp() {
        sessionKeyStore.clear();
        documentRepository.deleteAllInBatch();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    private void clockAt(long seconds) throws Exception {
        when(totpTimeProvider.getTime()).thenReturn(seconds);
    }

    private String codeAt(String secret, long seconds) throws Exception {
        return new DefaultCodeGenerator().generate(secret, Math.floorDiv(seconds, 30L));
    }

    private String json(Object o) throws Exception {
        return objectMapper.writeValueAsString(o);
    }

    @Test
    void changeMasterPassword_thenRevealWithAFreshCode_returnsThePassword() throws Exception {
        clockAt(START_SECONDS);
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_PASSWORD))))
                .andExpect(status().isOk());
        Cookie cookie = new Cookie(JwtService.COOKIE_NAME, jwtService.generateToken("alice", sessionKeyStore.getSessionId()));

        MvcResult setup = mockMvc.perform(post("/api/auth/totp/setup").cookie(cookie))
                .andExpect(status().isOk()).andReturn();
        String secret = objectMapper.readTree(setup.getResponse().getContentAsString()).get("secret").asString();
        mockMvc.perform(post("/api/auth/totp/confirm").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(new TotpConfirmRequest(codeAt(secret, START_SECONDS)))))
                .andExpect(status().isOk());

        MvcResult created = mockMvc.perform(post("/api/credentials").cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateCredentialRequest("Gmail", "a@gmail.com", "gmailPw1!", "", "", null))))
                .andExpect(status().isCreated()).andReturn();
        String location = created.getResponse().getHeader("Location");
        long id = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));

        mockMvc.perform(put("/api/auth/change-password").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(new ChangePasswordRequest(VALID_PASSWORD, VALID_NEW_PASSWORD))))
                .andExpect(status().isOk());
        Cookie newSession = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_NEW_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie(JwtService.COOKIE_NAME);

        // The new login ended the old session (one active unlock), so the old cookie is dead.
        mockMvc.perform(get("/api/credentials").cookie(cookie))
                .andExpect(status().isUnauthorized());

        // The item text and the title MAC survived the re-wrap: the list still decrypts, and a
        // second "Gmail" is still refused by the unique index (the title key was re-wrapped,
        // not replaced).
        mockMvc.perform(get("/api/credentials").cookie(newSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].purpose").value("Gmail"))
                .andExpect(jsonPath("$[0].username").value("a@gmail.com"));
        mockMvc.perform(post("/api/credentials").cookie(newSession).contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateCredentialRequest("Gmail", "other", "pw", "", "", null))))
                .andExpect(status().isConflict());

        // Next time step: the setup code is spent, so a fresh one is needed.
        long later = START_SECONDS + 30;
        clockAt(later);
        String fresh = codeAt(secret, later);
        mockMvc.perform(post("/api/credentials/" + id + "/reveal").cookie(newSession)
                .contentType(MediaType.APPLICATION_JSON).content(json(new RevealRequest(fresh))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").value("gmailPw1!"));

        // The same code a second time is a replay (the 401 comes from the code, not the session).
        mockMvc.perform(post("/api/credentials/" + id + "/reveal").cookie(newSession)
                .contentType(MediaType.APPLICATION_JSON).content(json(new RevealRequest(fresh))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("CODE_ALREADY_USED"));
    }

    @Test
    void items_createListUpdateFavouriteAndDuplicates_overHttp() throws Exception {
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json(new RegisterRequest("itemer", "itemer@example.com", VALID_PASSWORD))))
                .andExpect(status().isCreated());
        assertThat(userRepository.findByUsername("itemer").orElseThrow().isPlaintextScrubbed()).isTrue();
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("itemer", VALID_PASSWORD))))
                .andExpect(status().isOk());
        Cookie cookie = new Cookie(JwtService.COOKIE_NAME,
                jwtService.generateToken("itemer", sessionKeyStore.getSessionId()));
        Vault v = new Vault(cookie, null);

        long id = create(v, "Gmail", "gmailPw1!", "https://mail.google.com", "work", List.of("mail"));
        // Same title in another case, or with a trailing space, is another item; the exact one is not.
        create(v, "gmail", "pw", "", "", null);
        create(v, "Gmail ", "pw", "", "", null);
        mockMvc.perform(post("/api/credentials").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateCredentialRequest("Gmail", "x", "pw", "", "", null))))
                .andExpect(status().isConflict());
        // Notes and passwords share one title space.
        mockMvc.perform(post("/api/credentials/notes").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateNoteRequest("Gmail", "body", null))))
                .andExpect(status().isConflict());

        // What is stored is a blob and a MAC, never the text.
        Credential stored = credentialRepository.findById(id).orElseThrow();
        assertThat(stored.getDetailsEncrypted()).isNotNull();
        assertThat(stored.getTitleMac()).hasSize(32);
        assertThat(new String(stored.getDetailsEncrypted(), StandardCharsets.ISO_8859_1))
                .doesNotContain("Gmail").doesNotContain("mail.google.com");

        // Update with a password change re-seals the text under the new DEK: it still lists.
        mockMvc.perform(put("/api/credentials/" + id).cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(java.util.Map.of("username", "new-user", "password", "newGmailPw1!",
                        "url", "https://x.test", "notes", "n2", "tags", List.of("a", "b")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purpose").value("Gmail"))
                .andExpect(jsonPath("$.username").value("new-user"));
        mockMvc.perform(put("/api/credentials/" + id + "/favourite").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favourite").value(true))
                .andExpect(jsonPath("$.purpose").value("Gmail"));
        JsonNode item = byTitle(list(v), "Gmail");
        assertThat(item.get("username").asString()).isEqualTo("new-user");
        assertThat(item.get("url").asString()).isEqualTo("https://x.test");
        assertThat(item.get("notes").asString()).isEqualTo("n2");
        assertThat(tags(item)).containsExactly("a", "b");
        mockMvc.perform(get("/api/credentials/health").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id==" + id + ")].purpose").value("Gmail"));

        // Deleting frees the title.
        mockMvc.perform(delete("/api/credentials/" + id).cookie(cookie)).andExpect(status().isNoContent());
        create(v, "Gmail", "pw", "", "", null);
    }

    // --- export with its own password ---

    private static final String EXPORT_PASSWORD = "Exp0rt!Passw0rd";
    private static long exportClock = START_SECONDS + 100_000L;

    private record Vault(Cookie cookie, String secret) {}

    /** Next time step, so every code in these tests is newer than the last one accepted. */
    private long nextStep() throws Exception {
        exportClock += 30;
        clockAt(exportClock);
        return exportClock;
    }

    private Vault newVault(String username, String masterPassword) throws Exception {
        sessionKeyStore.clear();
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json(new RegisterRequest(username, username + "@example.com", masterPassword))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest(username, masterPassword))))
                .andExpect(status().isOk());
        Cookie cookie = new Cookie(JwtService.COOKIE_NAME,
                jwtService.generateToken(username, sessionKeyStore.getSessionId()));
        long now = nextStep();
        MvcResult setup = mockMvc.perform(post("/api/auth/totp/setup").cookie(cookie))
                .andExpect(status().isOk()).andReturn();
        String secret = objectMapper.readTree(setup.getResponse().getContentAsString()).get("secret").asString();
        mockMvc.perform(post("/api/auth/totp/confirm").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                .content(json(new TotpConfirmRequest(codeAt(secret, now)))))
                .andExpect(status().isOk());
        return new Vault(cookie, secret);
    }

    private void wipeVault() {
        sessionKeyStore.clear();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    private long create(Vault v, String purpose, String password, String url, String notes, List<String> tags)
            throws Exception {
        MvcResult r = mockMvc.perform(post("/api/credentials").cookie(v.cookie())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateCredentialRequest(purpose, "user-" + purpose, password, url, notes, tags))))
                .andExpect(status().isCreated()).andReturn();
        String location = r.getResponse().getHeader("Location");
        return Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
    }

    private String exportBody(String password, String code) throws Exception {
        return json(java.util.Map.of("password", password, "otp", code));
    }

    private MvcResult export(Vault v, String password) throws Exception {
        String code = codeAt(v.secret(), nextStep());
        return mockMvc.perform(post("/api/credentials/export").cookie(v.cookie())
                .contentType(MediaType.APPLICATION_JSON).content(exportBody(password, code)))
                .andExpect(status().isOk()).andReturn();
    }

    private String importBody(String exportJson, String password) throws Exception {
        ObjectNode node = (ObjectNode) objectMapper.readTree(exportJson);
        node.put("password", password);
        return objectMapper.writeValueAsString(node);
    }

    private ResultActions importFile(Vault v, String body) throws Exception {
        return mockMvc.perform(post("/api/credentials/import").cookie(v.cookie())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String reveal(Vault v, long id) throws Exception {
        String code = codeAt(v.secret(), nextStep());
        return objectMapper.readTree(mockMvc.perform(post("/api/credentials/" + id + "/reveal").cookie(v.cookie())
                .contentType(MediaType.APPLICATION_JSON).content(json(new RevealRequest(code))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .get("password").asString();
    }

    @Test
    void export_opensInAnotherVaultWithAnotherMasterPassword_andKeepsEverything() throws Exception {
        Vault a = newVault("vaulta", VALID_PASSWORD);
        long gmail = create(a, "Gmail", "gmailPw1!", "https://mail.google.com", "work account", List.of("mail", "work"));
        mockMvc.perform(post("/api/credentials/notes").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateNoteRequest("Wifi code", "the-secret-note-body", List.of("home")))))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/credentials/" + gmail + "/favourite").cookie(a.cookie()))
                .andExpect(status().isOk());
        LocalDateTime old = LocalDateTime.now().minusYears(2).withNano(0);
        Credential stored = credentialRepository.findById(gmail).orElseThrow();
        stored.setPasswordChangedAt(old);
        credentialRepository.save(stored);

        String file = export(a, EXPORT_PASSWORD).getResponse().getContentAsString();

        // Nothing about the contents is outside "data", and nothing readable is inside the file.
        assertThat(objectMapper.readTree(file).propertyNames()).containsExactlyInAnyOrder(
                "version", "kdf", "iterations", "salt", "data");
        assertThat(objectMapper.readTree(file).get("version").asInt()).isEqualTo(2);
        for (String secret : List.of("Gmail", "gmailPw1!", "user-Gmail", "mail.google.com", "work account",
                "Wifi code", "the-secret-note-body")) {
            assertThat(file).doesNotContain(secret);
            assertThat(new String(Base64.getDecoder().decode(
                    objectMapper.readTree(file).get("data").asString()), StandardCharsets.ISO_8859_1))
                    .doesNotContain(secret);
        }

        // A different vault: new master password, new salt, new authenticator.
        wipeVault();
        Vault b = newVault("vaultb", VALID_NEW_PASSWORD);
        importFile(b, importBody(file, EXPORT_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported").value(2))
                .andExpect(jsonPath("$.skipped").value(0));

        // The text is read back through the API (decrypted), the rest from the rows.
        JsonNode items = list(b);
        assertThat(items).hasSize(2);
        JsonNode mail = byTitle(items, "Gmail");
        JsonNode note = byTitle(items, "Wifi code");
        assertThat(mail.get("favourite").asBoolean()).isTrue();
        assertThat(credentialRepository.findById(mail.get("id").asLong()).orElseThrow().getPasswordChangedAt())
                .isEqualTo(old);
        assertThat(tags(mail)).containsExactly("mail", "work");
        assertThat(mail.get("url").asString()).isEqualTo("https://mail.google.com");
        assertThat(mail.get("notes").asString()).isEqualTo("work account");
        assertThat(mail.get("username").asString()).isEqualTo("user-Gmail");
        assertThat(note.get("credentialType").asString()).isEqualTo("NOTE");
        assertThat(note.get("favourite").asBoolean()).isFalse();
        assertThat(tags(note)).containsExactly("home");
        assertThat(reveal(b, mail.get("id").asLong())).isEqualTo("gmailPw1!");
        assertThat(reveal(b, note.get("id").asLong())).isEqualTo("the-secret-note-body");
    }

    private JsonNode list(Vault v) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/credentials").cookie(v.cookie()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode byTitle(JsonNode items, String title) {
        for (JsonNode item : items) {
            if (title.equals(item.get("purpose").asString())) return item;
        }
        throw new AssertionError("No item titled " + title);
    }

    private List<String> tags(JsonNode item) {
        List<String> tags = new java.util.ArrayList<>();
        item.get("tags").forEach(t -> tags.add(t.asString()));
        return tags;
    }

    @Test
    void export_stillImportsAfterTheMasterPasswordChanges() throws Exception {
        Vault a = newVault("changer", VALID_PASSWORD);
        create(a, "Gmail", "gmailPw1!", "", "", null);
        String file = export(a, EXPORT_PASSWORD).getResponse().getContentAsString();

        mockMvc.perform(put("/api/auth/change-password").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(json(new ChangePasswordRequest(VALID_PASSWORD, VALID_NEW_PASSWORD))))
                .andExpect(status().isOk());
        Cookie session = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("changer", VALID_NEW_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(JwtService.COOKIE_NAME);
        Vault after = new Vault(session, a.secret());
        credentialRepository.deleteAllInBatch();

        importFile(after, importBody(file, EXPORT_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported").value(1));
        long id = credentialRepository.findAll().get(0).getId();
        assertThat(reveal(after, id)).isEqualTo("gmailPw1!");
    }

    @Test
    void import_wrongPasswordOrDamagedFile_isRefusedWithOneMessageAndImportsNothing() throws Exception {
        Vault a = newVault("damaged", VALID_PASSWORD);
        create(a, "Gmail", "gmailPw1!", "", "", null);
        String file = export(a, EXPORT_PASSWORD).getResponse().getContentAsString();
        credentialRepository.deleteAllInBatch();

        ObjectNode flippedData = (ObjectNode) objectMapper.readTree(file);
        byte[] data = Base64.getDecoder().decode(flippedData.get("data").asString());
        data[data.length - 1] ^= 1;
        flippedData.put("data", Base64.getEncoder().encodeToString(data));

        ObjectNode otherSalt = (ObjectNode) objectMapper.readTree(file);
        otherSalt.put("salt", Base64.getEncoder().encodeToString(new byte[16]));

        ObjectNode otherIterations = (ObjectNode) objectMapper.readTree(file);
        otherIterations.put("iterations", 600_001);

        String[] bodies = {
                importBody(file, "Wr0ng!Passw0rdXX"),
                importBody(flippedData.toString(), EXPORT_PASSWORD),
                importBody(otherSalt.toString(), EXPORT_PASSWORD),
                importBody(otherIterations.toString(), EXPORT_PASSWORD)};
        for (String body : bodies) {
            importFile(a, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(
                            "Could not open this file. The export password may be wrong, or the file may be damaged."));
        }

        // Out-of-range iterations and another kdf are refused before any derivation.
        ObjectNode tooMany = (ObjectNode) objectMapper.readTree(file);
        tooMany.put("iterations", 2_000_001);
        importFile(a, importBody(tooMany.toString(), EXPORT_PASSWORD)).andExpect(status().isBadRequest());
        ObjectNode otherKdf = (ObjectNode) objectMapper.readTree(file);
        otherKdf.put("kdf", "PBKDF2WithHmacSHA1");
        importFile(a, importBody(otherKdf.toString(), EXPORT_PASSWORD)).andExpect(status().isBadRequest());
        ObjectNode unknownVersion = (ObjectNode) objectMapper.readTree(file);
        unknownVersion.put("version", 3);
        importFile(a, importBody(unknownVersion.toString(), EXPORT_PASSWORD)).andExpect(status().isBadRequest());

        assertThat(credentialRepository.count()).isZero();
        importFile(a, importBody(file, EXPORT_PASSWORD)).andExpect(jsonPath("$.imported").value(1));
    }

    @Test
    void export_needsAFreshValidCode_andAWeakPasswordDoesNotSpendIt() throws Exception {
        Vault a = newVault("coder", VALID_PASSWORD);
        create(a, "Gmail", "gmailPw1!", "", "", null);

        // Wrong code.
        nextStep();
        mockMvc.perform(post("/api/credentials/export").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(exportBody(EXPORT_PASSWORD, "000000")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.data").doesNotExist());

        // A weak password is refused before the code is checked, so the same code still works.
        String code = codeAt(a.secret(), nextStep());
        mockMvc.perform(post("/api/credentials/export").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(exportBody("weak", code)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/credentials/export").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(exportBody(EXPORT_PASSWORD, code)))
                .andExpect(status().isOk());

        // The same code again is a replay.
        mockMvc.perform(post("/api/credentials/export").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(exportBody(EXPORT_PASSWORD, code)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("CODE_ALREADY_USED"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void import_versionOneFile_opensInItsOwnVaultOnly() throws Exception {
        Vault a = newVault("oldfile", VALID_PASSWORD);
        String entries = "[{\"purpose\":\"Gmail\",\"username\":\"u\",\"password\":\"gmailPw1!\","
                + "\"url\":\"\",\"notes\":\"\",\"tags\":null,\"credentialType\":\"PASSWORD\",\"favourite\":true}]";
        byte[] blob = encryptionService.encrypt(entries.getBytes(StandardCharsets.UTF_8), sessionKeyStore.getKey());
        String v1 = json(java.util.Map.of("version", 1, "data", Base64.getEncoder().encodeToString(blob)));

        importFile(a, v1).andExpect(status().isOk()).andExpect(jsonPath("$.imported").value(1));
        Credential row = credentialRepository.findAll().get(0);
        assertThat(row.isFavourite()).isTrue();
        assertThat(reveal(a, row.getId())).isEqualTo("gmailPw1!");

        // After a master password change the vault has a new key: the old file no longer opens.
        mockMvc.perform(put("/api/auth/change-password").cookie(a.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(json(new ChangePasswordRequest(VALID_PASSWORD, VALID_NEW_PASSWORD))))
                .andExpect(status().isOk());
        Cookie session = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("oldfile", VALID_NEW_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(JwtService.COOKIE_NAME);
        credentialRepository.deleteAllInBatch();
        importFile(new Vault(session, a.secret()), v1)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("only in the vault that made it")));
        assertThat(credentialRepository.count()).isZero();
    }

    @Test
    void exportAndImport_areRecordedInTheAuditLog() throws Exception {
        Vault a = newVault("audited", VALID_PASSWORD);
        create(a, "Gmail", "gmailPw1!", "", "", null);
        String file = export(a, EXPORT_PASSWORD).getResponse().getContentAsString();
        credentialRepository.deleteAllInBatch();
        importFile(a, importBody(file, EXPORT_PASSWORD)).andExpect(status().isOk());

        assertThat(auditLogRepository.findAll()).extracting(l -> l.getAction())
                .contains(com.kavach.domain.AuditAction.VAULT_EXPORTED, com.kavach.domain.AuditAction.VAULT_IMPORTED);
    }

    @Test
    void import_entriesWithTheWrongTypes_are400AndNothingIsImported() throws Exception {
        Vault a = newVault("typed", VALID_PASSWORD);
        String good = "{\"purpose\":\"Good\",\"password\":\"pw\"}";
        String[] payloads = {
                "{\"not\":\"an array\"}",
                "[\"just a string\"]",
                "[" + good + ",{\"purpose\":5,\"password\":\"pw\"}]",
                "[" + good + ",{\"purpose\":\"X\",\"password\":\"pw\",\"favourite\":\"yes\"}]",
                "[" + good + ",{\"purpose\":\"X\",\"password\":\"pw\",\"passwordChangedAt\":\"yesterday\"}]",
                "[" + good + ",{\"purpose\":\"X\",\"password\":\"pw\",\"tags\":[\"a\"]}]"};
        for (String payload : payloads) {
            byte[] salt = new byte[16];
            byte[] key = keyDerivationService.deriveKey(EXPORT_PASSWORD.toCharArray(), salt, 600_000);
            byte[] blob = encryptionService.encrypt(payload.getBytes(StandardCharsets.UTF_8),
                    encryptionService.bytesToKey(key));
            String file = json(java.util.Map.of("version", 2, "kdf", "PBKDF2WithHmacSHA256", "iterations", 600_000,
                    "salt", Base64.getEncoder().encodeToString(salt), "data", Base64.getEncoder().encodeToString(blob)));
            importFile(a, importBody(file, EXPORT_PASSWORD)).andExpect(status().isBadRequest());
        }
        assertThat(credentialRepository.count()).isZero();
    }
}
