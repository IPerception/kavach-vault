package com.kavach.backup;

import com.kavach.document.DocumentFileStore;
import com.kavach.repository.DocumentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A real BackupService behind the controller, so the marker rejection is checked end to end. */
class BackupControllerTest {

    @TempDir
    Path tmp;

    Path dest;
    MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = Files.createDirectory(tmp.resolve("data"));
        dest = Files.createDirectory(tmp.resolve("dest"));
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dataDir.resolve("kavach.db"));
        BackupService service = new BackupService(ds, dataDir, "Anita", new DocumentFileStore(dataDir),
                new BackupDatabaseReader(), mock(DocumentRepository.class), () -> Optional.of("vault-1"));
        mockMvc = MockMvcBuilders.standaloneSetup(new BackupController(service)).build();
    }

    @Test
    void foreignMarkerIsReturnedAsA400WithTheReason() throws Exception {
        Files.createDirectory(dest.resolve("Anita"));
        Files.writeString(dest.resolve("Anita").resolve("kavach-vault-id.txt"), "another-vault");

        mockMvc.perform(put("/api/settings/backup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destination\":\"" + dest.toString().replace("\\", "\\\\") + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(BackupService.FOREIGN_FOLDER_MESSAGE));
    }

    @Test
    void getShowsTheChosenFolderAndTheEffectiveProfileFolder() throws Exception {
        mockMvc.perform(put("/api/settings/backup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destination\":\"" + dest.toString().replace("\\", "\\\\") + "\"}"))
                .andExpect(status().isNoContent());

        String body = mockMvc.perform(get("/api/settings/backup"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.destination").value(dest.toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("Anita");
    }

    @Test
    void runNowWithAForeignMarkerIsA400() throws Exception {
        mockMvc.perform(put("/api/settings/backup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destination\":\"" + dest.toString().replace("\\", "\\\\") + "\"}"))
                .andExpect(status().isNoContent());
        Files.createDirectory(dest.resolve("Anita"));
        Files.writeString(dest.resolve("Anita").resolve("kavach-vault-id.txt"), "another-vault");

        mockMvc.perform(post("/api/settings/backup/run"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(BackupService.FOREIGN_FOLDER_MESSAGE));
    }
}
