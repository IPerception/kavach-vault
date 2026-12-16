package com.kavach.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GlobalExceptionHandlerTest {

    @Autowired
    MockMvc mockMvc;

    @Test
    void unauthorizedAccess_returnsProblemDetailJson() throws Exception {
        // The custom AuthenticationEntryPoint must format 401 errors as RFC 7807 ProblemDetail.
        mockMvc.perform(get("/api/credentials"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").exists());
    }

    @Test
    void maxUploadSizeExceeded_returns413ProblemDetail() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ProblemDetail problem = handler.handleMaxUploadSize(new MaxUploadSizeExceededException(50L * 1024 * 1024));

        assertThat(problem.getStatus()).isEqualTo(413);
        assertThat(problem.getTitle()).isEqualTo("Payload Too Large");
    }

    @Test
    void vaultUpgradeFailure_returns503WithTheFixedMessageAndNeverTheCause() {
        ProblemDetail problem = new GlobalExceptionHandler().handleVaultUpgrade(
                new VaultUpgradeException(new IllegalStateException("secret cause text")));

        assertThat(problem.getStatus()).isEqualTo(503);
        assertThat(problem.getTitle()).isEqualTo("Service Unavailable");
        assertThat(problem.getDetail()).isEqualTo("Kavach could not finish encrypting this vault's item names. "
                + "Nothing was changed. Try again; details are in logs/kavach.log.");
    }

    @Test
    void codeAlreadyUsed_returns401WithCode() {
        ProblemDetail problem = new GlobalExceptionHandler().handleCodeAlreadyUsed(new CodeAlreadyUsedException());

        assertThat(problem.getStatus()).isEqualTo(401);
        assertThat(problem.getProperties()).containsEntry("code", "CODE_ALREADY_USED");
        assertThat(problem.getDetail()).isEqualTo("This code was already used. Wait for the next one.");
    }

    @Test
    void invalidOtp_returns401WithoutCode() {
        ProblemDetail problem = new GlobalExceptionHandler().handleInvalidOtp(new InvalidOtpException());

        assertThat(problem.getStatus()).isEqualTo(401);
        assertThat(problem.getProperties()).isNull();
    }

    @Test
    void documentNotFound_returns404() {
        ProblemDetail problem = new GlobalExceptionHandler().handleDocumentNotFound(new DocumentNotFoundException(5L));

        assertThat(problem.getStatus()).isEqualTo(404);
        assertThat(problem.getTitle()).isEqualTo("Not Found");
    }

    @Test
    void unsupportedDocumentType_returns415() {
        ProblemDetail problem = new GlobalExceptionHandler()
                .handleUnsupportedDocumentType(new UnsupportedDocumentTypeException());

        assertThat(problem.getStatus()).isEqualTo(415);
    }

    @Test
    void documentFileException_returns409WithCodeProperty() {
        ProblemDetail problem = new GlobalExceptionHandler().handleDocumentFile(
                new DocumentFileException(DocumentFileException.NOT_IN_BACKUP, "not there"));

        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getProperties()).containsEntry("code", "NOT_IN_BACKUP");
    }
}
