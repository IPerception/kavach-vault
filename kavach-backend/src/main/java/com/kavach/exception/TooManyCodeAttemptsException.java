package com.kavach.exception;

public class TooManyCodeAttemptsException extends RuntimeException {
    public TooManyCodeAttemptsException() {
        super("Too many incorrect codes. Try again in a few minutes.");
    }
}
