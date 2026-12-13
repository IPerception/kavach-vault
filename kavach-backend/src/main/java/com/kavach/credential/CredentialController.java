package com.kavach.credential;

import com.kavach.dto.BreachCheckResult;
import com.kavach.dto.CredentialHealthDto;
import com.kavach.dto.CredentialSummaryDto;
import com.kavach.dto.ExportResponse;
import com.kavach.dto.ImportResult;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.CreateNoteRequest;
import com.kavach.dto.request.ExportRequest;
import com.kavach.dto.request.ImportRequest;
import com.kavach.dto.request.UpdateCredentialRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/credentials")
public class CredentialController {

    private final CredentialService credentialService;
    private final CsvImportService csvImportService;
    private final VaultExportService vaultExportService;

    public CredentialController(CredentialService credentialService, CsvImportService csvImportService,
                                VaultExportService vaultExportService) {
        this.credentialService = credentialService;
        this.csvImportService = csvImportService;
        this.vaultExportService = vaultExportService;
    }

    @PostMapping
    public ResponseEntity<CredentialSummaryDto> create(
            @Valid @RequestBody CreateCredentialRequest request,
            @AuthenticationPrincipal String username) {
        CredentialSummaryDto created = credentialService.create(request, username);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.getId())
                .toUri();
        return ResponseEntity.created(location).body(created);
    }

    @GetMapping
    public ResponseEntity<List<CredentialSummaryDto>> list(
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(credentialService.list(username));
    }

    @PutMapping("/{id}")
    public ResponseEntity<CredentialSummaryDto> update(
            @PathVariable Long id,
            @Valid @RequestBody UpdateCredentialRequest request,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(credentialService.update(id, request, username));
    }

    @GetMapping("/health")
    public ResponseEntity<List<CredentialHealthDto>> health(
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(credentialService.healthReport(username));
    }

    @GetMapping("/breach-check")
    public ResponseEntity<List<BreachCheckResult>> breachCheck(
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(credentialService.checkBreaches(username));
    }

    @PostMapping("/export")
    public ResponseEntity<ExportResponse> export(
            @Valid @RequestBody ExportRequest request,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(vaultExportService.export(request, username));
    }

    @PostMapping("/import")
    public ResponseEntity<ImportResult> importVault(
            @RequestBody ImportRequest request,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(vaultExportService.importVault(request, username));
    }

    @PostMapping(value = "/import-csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ImportResult> importCsv(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(csvImportService.importCsv(file, username));
    }

    @PostMapping("/notes")
    public ResponseEntity<CredentialSummaryDto> createNote(
            @Valid @RequestBody CreateNoteRequest request,
            @AuthenticationPrincipal String username) {
        CredentialSummaryDto created = credentialService.createNote(request, username);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .replacePath("/api/credentials/{id}")
                .buildAndExpand(created.getId())
                .toUri();
        return ResponseEntity.created(location).body(created);
    }

    @PutMapping("/{id}/favourite")
    public ResponseEntity<CredentialSummaryDto> toggleFavourite(
            @PathVariable Long id,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(credentialService.toggleFavourite(id, username));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable Long id,
            @AuthenticationPrincipal String username) {
        credentialService.delete(id, username);
        return ResponseEntity.noContent().build();
    }
}
