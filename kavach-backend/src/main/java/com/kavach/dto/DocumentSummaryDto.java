package com.kavach.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

/**
 * Safe public view of a document: the decrypted title plus metadata, never keys or file ids.
 * fileMissing is true when the row exists but its encrypted file is gone from disk.
 * unreadable is true when the row's key or title cannot be decrypted (the title is then a
 * placeholder); one bad row must not hide the rest of the list.
 */
@Getter
@Builder
@AllArgsConstructor
public class DocumentSummaryDto {

    private final Long id;
    private final String title;
    private final String mimeType;
    private final long sizeBytes;
    private final LocalDateTime createdAt;
    private final LocalDateTime updatedAt;
    private final boolean fileMissing;
    private final boolean unreadable;
}
