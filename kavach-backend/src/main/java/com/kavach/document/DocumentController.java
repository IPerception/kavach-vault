package com.kavach.document;

import com.kavach.dto.DocumentSummaryDto;
import com.kavach.dto.request.RevealRequest;
import com.kavach.dto.request.UpdateDocumentRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;

/** Every response carries Cache-Control: no-store; document bytes are never cacheable. */
@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private static final int MAX_FILENAME_LENGTH = 80;

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @GetMapping
    public ResponseEntity<List<DocumentSummaryDto>> list(@AuthenticationPrincipal String username) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(documentService.list(username));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentSummaryDto> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("title") String title,
            @AuthenticationPrincipal String username) {
        DocumentSummaryDto created = documentService.upload(file, title, username);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.getId())
                .toUri();
        return ResponseEntity.created(location).cacheControl(CacheControl.noStore()).body(created);
    }

    @PutMapping("/{id}")
    public ResponseEntity<DocumentSummaryDto> rename(
            @PathVariable Long id,
            @Valid @RequestBody UpdateDocumentRequest request,
            @AuthenticationPrincipal String username) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(documentService.rename(id, request, username));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, @AuthenticationPrincipal String username) {
        documentService.delete(id, username);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/{id}/content")
    public void content(
            @PathVariable Long id,
            @Valid @RequestBody RevealRequest request,
            @AuthenticationPrincipal String username,
            HttpServletResponse response) throws IOException {
        DocumentService.DocumentContent content = documentService.openForView(id, request.getOtp(), username);
        writeBytes(response, content, null);
    }

    @PostMapping("/{id}/download")
    public void download(
            @PathVariable Long id,
            @Valid @RequestBody RevealRequest request,
            @AuthenticationPrincipal String username,
            HttpServletResponse response) throws IOException {
        DocumentService.DocumentContent content = documentService.openForDownload(id, request.getOtp(), username);
        String filename = safeFilename(content.title(), content.mimeType());
        writeBytes(response, content, ContentDisposition.attachment().filename(filename).build().toString());
    }

    @PostMapping("/{id}/restore")
    public ResponseEntity<Void> restore(@PathVariable Long id, @AuthenticationPrincipal String username) {
        documentService.restore(id, username);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    // Written straight to the response (not as a ResponseEntity<byte[]>) so the plaintext
    // buffer can be zeroed as soon as it has been sent.
    private static void writeBytes(HttpServletResponse response, DocumentService.DocumentContent content,
                                   String contentDisposition) throws IOException {
        byte[] data = content.data();
        try {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(content.mimeType());
            response.setContentLength(data.length);
            response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
            if (contentDisposition != null) {
                response.setHeader(HttpHeaders.CONTENT_DISPOSITION, contentDisposition);
            }
            response.getOutputStream().write(data);
            response.flushBuffer();
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    /**
     * A download name derived from the title, reduced to a conservative ASCII set so it can
     * never inject header syntax or a path. The original upload filename is not stored.
     */
    static String safeFilename(String title, String mimeType) {
        String base = title == null ? "" : title.replaceAll("[^A-Za-z0-9 ._-]", "_").strip();
        base = base.replaceAll("^[. ]+", "");
        if (base.length() > MAX_FILENAME_LENGTH) {
            base = base.substring(0, MAX_FILENAME_LENGTH).strip();
        }
        if (base.isEmpty() || base.chars().allMatch(c -> c == '_')) {
            base = "document";
        }
        String extension = DocumentType.fromMimeType(mimeType).map(DocumentType::extension).orElse("bin");
        return base + "." + extension;
    }
}
