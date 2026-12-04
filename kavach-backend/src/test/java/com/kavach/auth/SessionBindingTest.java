package com.kavach.auth;

import com.kavach.crypto.SessionKeyStore;
import com.kavach.dto.request.ChangePasswordRequest;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.SecretKey;

import static com.kavach.TestConstants.VALID_NEW_PASSWORD;
import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The session JWT is bound to the current unlock (sid claim checked against SessionKeyStore). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SessionBindingTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired VaultUserRepository userRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired SessionKeyStore sessionKeyStore;
    @Autowired JwtService jwtService;
    @Autowired SecretKey jwtSigningKey;

    @BeforeEach
    void setUp() throws Exception {
        sessionKeyStore.clear();
        auditLogRepository.deleteAllInBatch();
        credentialRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();

        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD))))
                .andExpect(status().isCreated());
    }

    @Test
    void tokenCopiedBeforeLogout_isRejectedAfterLogoutAndNothingDeleted() throws Exception {
        Cookie copied = login();
        MvcResult created = mockMvc.perform(post("/api/credentials")
                .cookie(copied)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CreateCredentialRequest("Gmail", "a@gmail.com", "gmailPw1!", "", "", null))))
                .andExpect(status().isCreated())
                .andReturn();
        String location = created.getResponse().getHeader("Location");

        mockMvc.perform(post("/api/auth/logout").cookie(copied)).andExpect(status().isOk());

        mockMvc.perform(get("/api/credentials").cookie(copied))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        mockMvc.perform(delete(location).cookie(copied))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        assertThat(credentialRepository.count()).isEqualTo(1);
    }

    @Test
    void secondLogin_invalidatesFirstLoginsToken() throws Exception {
        Cookie first = login();
        Cookie second = login();

        mockMvc.perform(get("/api/credentials").cookie(first)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/credentials").cookie(second)).andExpect(status().isOk());
    }

    @Test
    void changePassword_keepsSessionWorking() throws Exception {
        Cookie cookie = login();

        MvcResult result = mockMvc.perform(put("/api/auth/change-password")
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new ChangePasswordRequest(VALID_PASSWORD, VALID_NEW_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();

        // The filter refreshed the cookie before the controller ran; it must still be accepted.
        Cookie refreshed = new Cookie(JwtService.COOKIE_NAME,
                result.getResponse().getCookie(JwtService.COOKIE_NAME).getValue());
        mockMvc.perform(get("/api/credentials").cookie(refreshed)).andExpect(status().isOk());
        mockMvc.perform(get("/api/credentials").cookie(cookie)).andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_PASSWORD))))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_NEW_PASSWORD))))
                .andExpect(status().isOk());
    }

    @Test
    void forgedTokenWithoutSid_isRejected() throws Exception {
        login();
        String forged = Jwts.builder().subject("alice")
                .signWith(jwtSigningKey, Jwts.SIG.HS256).compact();

        mockMvc.perform(get("/api/credentials").cookie(new Cookie(JwtService.COOKIE_NAME, forged)))
                .andExpect(status().isUnauthorized());
    }

    private Cookie login() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return new Cookie(JwtService.COOKIE_NAME,
                result.getResponse().getCookie(JwtService.COOKIE_NAME).getValue());
    }

    private String json(Object obj) throws Exception {
        return objectMapper.writeValueAsString(obj);
    }
}
