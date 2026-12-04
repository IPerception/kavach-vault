package com.kavach.exception;

/**
 * A document's encrypted file (or a backup copy of it) is unavailable or unusable. The code
 * is returned to the client as a "code" property on the 409 ProblemDetail.
 */
public class DocumentFileException extends RuntimeException {

    public static final String FILE_MISSING = "DOCUMENT_FILE_MISSING";
    public static final String FILE_CORRUPT = "DOCUMENT_FILE_CORRUPT";
    public static final String NO_BACKUP_DESTINATION = "NO_BACKUP_DESTINATION";
    public static final String NOT_IN_BACKUP = "NOT_IN_BACKUP";
    public static final String BACKUP_COPY_CORRUPT = "BACKUP_COPY_CORRUPT";

    private final String code;

    public DocumentFileException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
