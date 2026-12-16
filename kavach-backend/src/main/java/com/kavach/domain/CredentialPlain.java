package com.kavach.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Item text that has not been encrypted yet: the holding table credential_plain, filled by the
 * migration from the old plain columns and emptied by ItemTextConversion at the first unlock
 * (rows are deleted once their encrypted copy has been checked). A row that stays here is an
 * item whose key no longer opens (it cannot be converted); it keeps listing with this text and
 * is removed with the item (ON DELETE CASCADE). tags is the old comma-joined string.
 */
@Entity
@Table(name = "credential_plain")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CredentialPlain {

    @Id
    @Column(name = "credential_id")
    private Long credentialId;

    @Column(nullable = false)
    private String purpose;

    @Column(nullable = false)
    private String username;

    @Column
    private String url;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(columnDefinition = "TEXT")
    private String tags;

    // The text of a held item: keep it out of any log line.
    @Override
    public String toString() {
        return "CredentialPlain[" + credentialId + "]";
    }
}
