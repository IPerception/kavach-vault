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
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * One stored credential (e.g. "Gmail", "GitHub SSH key").
 *
 * No plaintext password or item text is ever stored. The binary blobs each embed their own IV:
 *
 *   encryptedPassword: [IV(12 bytes) | ciphertext | GCM tag(16 bytes)]
 *                       AES-256-GCM(plaintext, DEK)
 *   detailsEncrypted:  [IV(12 bytes) | ciphertext | GCM tag(16 bytes)]
 *                       AES-256-GCM(title, username, url, notes and tags as JSON, DEK)
 *   dekEncrypted:      [IV(12 bytes) | ciphertext | GCM tag(16 bytes)]
 *                       AES-256-GCM(DEK, masterKey)
 *
 * detailsEncrypted is null only for a row not yet converted from the pre-encryption layout
 * (its text then waits in credential_plain, see CredentialPlain). The UNIQUE constraint on
 * (user_id, title_mac) prevents duplicate titles without storing them: titleMac is
 * HMAC-SHA256(per-vault title key, exact title). Violation is caught as a 409 Conflict at the
 * API layer.
 */
@Entity
@Table(
        name = "credential",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_credential_user_title_mac",
                columnNames = {"user_id", "title_mac"}
        )
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Credential {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private VaultUser user;

    @Column(name = "encrypted_password", nullable = false)
    private byte[] encryptedPassword;

    @Column(name = "dek_encrypted", nullable = false)
    private byte[] dekEncrypted;

    @Column(name = "details_encrypted")
    private byte[] detailsEncrypted;

    @Column(name = "title_mac")
    private byte[] titleMac;

    @Column(name = "credential_type", nullable = false)
    private String credentialType;

    @Column(nullable = false)
    private boolean favourite;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "password_changed_at")
    private LocalDateTime passwordChangedAt;
}
