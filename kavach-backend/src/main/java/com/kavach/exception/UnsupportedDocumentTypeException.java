package com.kavach.exception;

public class UnsupportedDocumentTypeException extends RuntimeException {
    public UnsupportedDocumentTypeException() {
        super("Unsupported file type. Only PDF, PNG, JPEG, GIF and WebP files can be stored.");
    }
}
