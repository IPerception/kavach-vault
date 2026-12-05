package com.kavach.crypto;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Holds the derived master key in RAM for the duration of an unlocked session.
 * All access is synchronized — only one thread touches the key material at a time.
 *
 * The key is never written to disk. Calling clear() zeros the internal byte array
 * before releasing the reference, minimising the window where the key sits in heap
 * memory after logout.
 *
 * Each unlock also gets a random session id, carried in the JWT as the "sid" claim and
 * checked by JwtAuthFilter. Clearing the store drops the id, so every token issued for
 * that unlock stops working at once (lock, logout, shutdown). Kavach is single-user with
 * one active unlock: a new login replaces the id and invalidates earlier tokens.
 */
@Component
public class SessionKeyStore {

    // Package-private for reflection in tests
    byte[] rawKey = null;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SESSION_ID_BYTES = 24;

    private String sessionId = null;

    /** Starts a new unlocked session: stores the key and issues a NEW session id. */
    public synchronized void startSession(SecretKey key) {
        replaceKey(key);
        byte[] id = new byte[SESSION_ID_BYTES];
        RANDOM.nextBytes(id);
        sessionId = Base64.getUrlEncoder().withoutPadding().encodeToString(id);
    }

    /**
     * Replaces the key of the current session (master password change), KEEPING the
     * session id so the user's own token stays valid. Starts a session if none exists.
     */
    public synchronized void storeKey(SecretKey key) {
        if (sessionId == null) {
            startSession(key);
            return;
        }
        replaceKey(key);
    }

    private void replaceKey(SecretKey key) {
        if (key == null) throw new IllegalArgumentException("Key must not be null");
        if (rawKey != null) {
            Arrays.fill(rawKey, (byte) 0);
        }
        byte[] encoded = key.getEncoded();
        rawKey = Arrays.copyOf(encoded, encoded.length);
    }

    public synchronized String getSessionId() {
        if (sessionId == null) {
            throw new IllegalStateException("Vault is locked - no active session");
        }
        return sessionId;
    }

    /** Constant-time check that sid belongs to the current unlock; false when locked. */
    public synchronized boolean isCurrentSession(String sid) {
        if (sid == null || sessionId == null) return false;
        return MessageDigest.isEqual(
                sid.getBytes(StandardCharsets.UTF_8),
                sessionId.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized SecretKey getKey() {
        if (rawKey == null) {
            throw new IllegalStateException("Vault is locked — no master key in memory");
        }
        byte[] copy = Arrays.copyOf(rawKey, rawKey.length);
        return new SecretKeySpec(copy, "AES");
    }

    public synchronized boolean isUnlocked() {
        return rawKey != null;
    }

    /** Also runs when the application context closes, so the key never outlives the app. */
    @PreDestroy
    public synchronized void clear() {
        if (rawKey != null) {
            Arrays.fill(rawKey, (byte) 0);
            rawKey = null;
        }
        sessionId = null;
    }
}
