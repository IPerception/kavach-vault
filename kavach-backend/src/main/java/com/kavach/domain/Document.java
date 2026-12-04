package com.kavach.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Metadata for one encrypted document (PDF or image). The content is not in the database:
 * it is the file documents/{fileId}.kvdoc beside the database.
 *
 *   dekEncrypted:   [IV | ciphertext | tag]  AES-256-GCM(DEK, masterKey)
 *   titleEncrypted: [IV | ciphertext | tag]  AES-256-GCM(title, DEK)
 *   the .kvdoc file: [IV | ciphertext | tag] AES-256-GCM(content, DEK)
 *
 * The title is under the document's DEK (not the master key) so a master password change
 * only has to re-wrap dekEncrypted. The original filename is never stored.
 */
@Entity
@Table(name = "document")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Document {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private VaultUser user;

    @Column(name = "title_encrypted", nullable = false)
    private byte[] titleEncrypted;

    @Column(name = "mime_type", nullable = false)
    private String mimeType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    /** 32 lowercase hex characters; names the .kvdoc file. */
    @Column(name = "file_id", nullable = false, unique = true)
    private String fileId;

    @Column(name = "dek_encrypted", nullable = false)
    private byte[] dekEncrypted;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
