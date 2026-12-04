package com.kavach;

import com.kavach.auth.JwtService;
import com.kavach.crypto.SessionKeyStore;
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
import tools.jackson.databind.ObjectMapper;

import static com.kavach.TestConstants.VALID_NEW_PASSWORD;
import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.mockito.Mockito.when;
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
}
