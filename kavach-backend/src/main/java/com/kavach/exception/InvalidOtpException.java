package com.kavach.exception;

public class InvalidOtpException extends RuntimeException {
    public InvalidOtpException() {
        super("Invalid or expired OTP");
    }

    protected InvalidOtpException(String message) {
        super(message);
    }
}
