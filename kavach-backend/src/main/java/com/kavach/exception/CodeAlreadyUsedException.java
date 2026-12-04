package com.kavach.exception;

/**
 * The submitted TOTP code is correct but was already accepted (or is older than the last
 * accepted one), so it cannot be used again. Still a 401, with the ProblemDetail property
 * code=CODE_ALREADY_USED so the UI can tell the user to wait for the next code. Extends
 * {@link InvalidOtpException} so every existing handler of an invalid code covers it.
 */
public class CodeAlreadyUsedException extends InvalidOtpException {

    public static final String CODE = "CODE_ALREADY_USED";

    public CodeAlreadyUsedException() {
        super("This code was already used. Wait for the next one.");
    }
}
