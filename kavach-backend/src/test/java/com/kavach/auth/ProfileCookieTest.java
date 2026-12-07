package com.kavach.auth;

import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With kavach.profile set, login and logout use the profile's own cookie name. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "kavach.profile=Anita")
class ProfileCookieTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired VaultUserRepository userRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired SessionKeyStore sessionKeyStore;

    @BeforeEach
    void setUp() {
        sessionKeyStore.clear();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    @Test
    void login_setsTheProfileCookie() throws Exception {
        register();

        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new LoginRequest("alice", VALID_PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("kavach-token-anita=")))
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")));
    }

    @Test
    void logout_clearsTheProfileCookie() throws Exception {
        mockMvc.perform(post("/api/auth/logout"))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("kavach-token-anita=")))
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
    }

    @Test
    void defaultNamedCookie_isNotAcceptedAndNotCleared() throws Exception {
        mockMvc.perform(get("/api/credentials").cookie(new Cookie("kavach-token", "x")))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    private void register() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD))))
                .andExpect(status().isCreated());
    }
}
