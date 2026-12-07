package com.kavach.document;

import tools.jackson.databind.ObjectMapper;
import com.kavach.auth.JwtService;
import com.kavach.backup.BackupService;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.dto.request.RevealRequest;
import com.kavach.dto.request.UpdateDocumentRequest;
import com.kavach.repository.AuditLogRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import com.kavach.totp.TotpService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.FileSystemUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.kavach.TestConstants.VALID_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentControllerTest {

    // Upload zeroes the byte[] a MockMultipartFile hands out, so every upload gets a clone.
    private static final byte[] PDF = "%PDF-1.7\nSECRET-BODY".getBytes(StandardCharsets.UTF_8);

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired VaultUserRepository userRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired CredentialRepository credentialRepository;
    @Autowired DocumentRepository documentRepository;
    @Autowired DocumentFileStore fileStore;
    @Autowired SessionKeyStore sessionKeyStore;
    @Autowired JwtService jwtService;
    @MockitoBean TotpService totpService;
    @MockitoBean BackupService backupService;

    @TempDir Path backupDest;

    private Cookie jwtCookie;

    @BeforeEach
    void setUp() throws Exception {
        cleanUp();
        when(totpService.isValidCode(eq("123456"), any())).thenReturn(true);
        when(totpService.isValidCode(eq("000000"), any())).thenReturn(false);

        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RegisterRequest("alice", "alice@example.com", VALID_PASSWORD))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new LoginRequest("alice", VALID_PASSWORD))))
                .andExpect(status().isOk());
        jwtCookie = new Cookie(JwtService.COOKIE_NAME, jwtService.generateToken("alice", sessionKeyStore.getSessionId()));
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

    private long upload(String title, byte[] content) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "scan.pdf", "application/pdf", content.clone()))
                .param("title", title)
                .cookie(jwtCookie))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asLong();
    }

    private String fileIdOf(long id) {
        return documentRepository.findById(id).orElseThrow().getFileId();
    }

    @Test
    void uploadReturns201WithLocationNoStoreAndNoSecrets() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "scan.pdf", "application/pdf", PDF.clone()))
                .param("title", "Passport")
                .cookie(jwtCookie))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/documents/")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.title").value("Passport"))
                .andExpect(jsonPath("$.mimeType").value("application/pdf"))
                .andExpect(jsonPath("$.sizeBytes").value(PDF.length))
                .andExpect(jsonPath("$.fileMissing").value(false))
                .andExpect(jsonPath("$.fileId").doesNotExist())
                .andExpect(jsonPath("$.dekEncrypted").doesNotExist())
                .andExpect(jsonPath("$.titleEncrypted").doesNotExist());
    }

    @Test
    void listReturnsDocumentsWithDecryptedTitlesAndNoStore() throws Exception {
        upload("Passport", PDF);

        mockMvc.perform(get("/api/documents").cookie(jwtCookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Passport"))
                .andExpect(jsonPath("$[0].fileMissing").value(false));
    }

    @Test
    void contentWithValidCodeReturnsTheBytesWithNoStoreAndRightType() throws Exception {
        long id = upload("Passport", PDF);

        byte[] body = mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().doesNotExist("Content-Disposition"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body).isEqualTo(PDF);
        assertThat(auditLogRepository.findAll()).extracting(a -> a.getAction())
                .contains(AuditAction.DOCUMENT_UPLOADED, AuditAction.DOCUMENT_VIEWED);
    }

    @Test
    void downloadIsAnAttachmentNamedFromTheSanitizedTitle() throws Exception {
        long id = upload("../../Passport scan?", PDF);

        mockMvc.perform(post("/api/documents/{id}/download", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Content-Disposition", startsWith("attachment")))
                .andExpect(header().string("Content-Disposition", containsString("filename=\"_.._Passport scan_.pdf\"")))
                .andExpect(content().bytes(PDF));
        assertThat(auditLogRepository.findAll()).extracting(a -> a.getAction())
                .contains(AuditAction.DOCUMENT_DOWNLOADED);
    }

    @Test
    void wrongCodeReturns401AndNoBytes() throws Exception {
        long id = upload("Passport", PDF);

        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("000000"))))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void replayedCodeReturns401WithCodeAlreadyUsed() throws Exception {
        long id = upload("Passport", PDF);
        when(totpService.isValidCode(eq("111111"), any())).thenThrow(new com.kavach.exception.CodeAlreadyUsedException());

        mockMvc.perform(post("/api/documents/{id}/download", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("111111"))))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("CODE_ALREADY_USED"));
    }

    @Test
    void blankCodeReturns400() throws Exception {
        long id = upload("Passport", PDF);

        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"otp\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unsupportedTypeReturns415ProblemDetail() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "x.svg", "image/svg+xml",
                        "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8)))
                .param("title", "Logo")
                .cookie(jwtCookie))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void missingTitleOrFileReturns400() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "x.pdf", "application/pdf", PDF.clone()))
                .cookie(jwtCookie))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/documents").param("title", "T").cookie(jwtCookie))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "x.pdf", "application/pdf", PDF.clone()))
                .param("title", "   ")
                .cookie(jwtCookie))
                .andExpect(status().isBadRequest());
    }

    @Test
    void renameUpdatesTheTitle() throws Exception {
        long id = upload("Old", PDF);

        mockMvc.perform(put("/api/documents/{id}", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new UpdateDocumentRequest("New"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("New"));
        mockMvc.perform(get("/api/documents").cookie(jwtCookie))
                .andExpect(jsonPath("$[0].title").value("New"));
    }

    @Test
    void renameWithBlankTitleReturns400() throws Exception {
        long id = upload("Old", PDF);

        mockMvc.perform(put("/api/documents/{id}", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deleteReturns204RemovesTheFileAndThenTheDocumentIs404() throws Exception {
        long id = upload("Passport", PDF);
        String fileId = fileIdOf(id);

        mockMvc.perform(delete("/api/documents/{id}", id).cookie(jwtCookie))
                .andExpect(status().isNoContent());

        assertThat(fileStore.exists(fileId)).isFalse();
        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/documents/{id}", id).cookie(jwtCookie))
                .andExpect(status().isNotFound());
    }

    @Test
    void unknownIdReturns404() throws Exception {
        mockMvc.perform(put("/api/documents/{id}", 99999)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new UpdateDocumentRequest("x"))))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void missingFileIsFlaggedAndOpenReturns409WithCode() throws Exception {
        long id = upload("Passport", PDF);
        Files.delete(fileStore.path(fileIdOf(id)));

        mockMvc.perform(get("/api/documents").cookie(jwtCookie))
                .andExpect(jsonPath("$[0].fileMissing").value(true));
        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_FILE_MISSING"));
        mockMvc.perform(post("/api/documents/{id}/download", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_FILE_MISSING"));
    }

    @Test
    void corruptFileReturns409WithCode() throws Exception {
        long id = upload("Passport", PDF);
        Files.write(fileStore.path(fileIdOf(id)), new byte[40]);

        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_FILE_CORRUPT"));
    }

    @Test
    void restoreReturns204AndRebringsTheFileFromTheMirror() throws Exception {
        long id = upload("Passport", PDF);
        String fileId = fileIdOf(id);
        Path mirror = Files.createDirectories(BackupService.mirrorDir(backupDest));
        Files.copy(fileStore.path(fileId), mirror.resolve(fileId + ".kvdoc"));
        Files.delete(fileStore.path(fileId));
        when(backupService.getDestination()).thenReturn(backupDest.toString());
        when(backupService.effectiveFolder(any())).thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(post("/api/documents/{id}/restore", id).cookie(jwtCookie))
                .andExpect(status().isNoContent());

        assertThat(fileStore.exists(fileId)).isTrue();
        mockMvc.perform(post("/api/documents/{id}/content", id)
                .cookie(jwtCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new RevealRequest("123456"))))
                .andExpect(status().isOk())
                .andExpect(content().bytes(PDF));
        assertThat(auditLogRepository.findAll()).extracting(a -> a.getAction())
                .contains(AuditAction.DOCUMENT_RESTORED);
    }

    @Test
    void restoreErrorsCarryTheirCode() throws Exception {
        long id = upload("Passport", PDF);
        Files.delete(fileStore.path(fileIdOf(id)));

        when(backupService.getDestination()).thenReturn(null);
        mockMvc.perform(post("/api/documents/{id}/restore", id).cookie(jwtCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_BACKUP_DESTINATION"));

        when(backupService.getDestination()).thenReturn(backupDest.toString());
        when(backupService.effectiveFolder(any())).thenAnswer(inv -> inv.getArgument(0));
        mockMvc.perform(post("/api/documents/{id}/restore", id).cookie(jwtCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_IN_BACKUP"));
    }

    @Test
    void everyEndpointRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/documents")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/documents/1/content").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/documents/1/restore")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/documents/1")).andExpect(status().isUnauthorized());
    }

    @Test
    void safeFilenameKeepsOnlyAConservativeCharacterSet() {
        assertThat(DocumentController.safeFilename("Passport 2026", "application/pdf")).isEqualTo("Passport 2026.pdf");
        assertThat(DocumentController.safeFilename("a\r\nb\"c;d/e\\f", "image/png")).isEqualTo("a__b_c_d_e_f.png");
        assertThat(DocumentController.safeFilename("..hidden", "image/jpeg")).isEqualTo("hidden.jpg");
        assertThat(DocumentController.safeFilename("   ", "image/gif")).isEqualTo("document.gif");
        assertThat(DocumentController.safeFilename("\u00e9\u00e8", "image/webp")).isEqualTo("document.webp");
        assertThat(DocumentController.safeFilename(null, "application/pdf")).isEqualTo("document.pdf");
        assertThat(DocumentController.safeFilename("x".repeat(500), "application/pdf")).hasSize(80 + ".pdf".length());
        assertThat(DocumentController.safeFilename("t", "weird/type")).isEqualTo("t.bin");
    }

    private String json(Object o) throws Exception {
        return objectMapper.writeValueAsString(o);
    }
}
