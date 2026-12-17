package com.kavach.exception;

/**
 * Thrown at unlock when the one-time encryption of item names, usernames, notes and tags could
 * not be finished. The conversion is one transaction, so nothing was changed and the next
 * unlock simply tries again. The message is shown to the user; the cause goes to the log only.
 */
public class VaultUpgradeException extends RuntimeException {

    public static final String MESSAGE = "Kavach could not finish encrypting this vault's item names. "
            + "Nothing was changed. Try again; details are in logs/kavach.log.";

    public VaultUpgradeException(Throwable cause) {
        super(MESSAGE, cause);
    }
}
