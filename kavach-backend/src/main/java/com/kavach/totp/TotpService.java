package com.kavach.totp;

import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.VaultUser;
import com.kavach.dto.TotpSetupResponse;
import com.kavach.exception.CodeAlreadyUsedException;
import com.kavach.exception.InvalidOtpException;
import com.kavach.exception.TooManyCodeAttemptsException;
import com.kavach.repository.VaultUserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;

/**
 * Every TOTP code in the app is checked here (setup confirmation, credential reveal, document
 * open and download), so two protections live here:
 * <ul>
 *   <li>A per-user failed-code limit: after {@link #MAX_FAILED_CODES} failures within
 *       {@link #FAILURE_WINDOW}, further attempts (even correct ones) are rejected with
 *       {@link TooManyCodeAttemptsException} until the window passes. A success resets it.</li>
 *   <li>Single use: a code is accepted only if its time step is newer than the last one
 *       accepted for that user, so an observed code cannot be replayed. A replay throws
 *       {@link CodeAlreadyUsedException} and does not count as a failed guess.</li>
 * </ul>
 * Both are in memory and reset on restart.
 */
@Service
public class TotpService {

    private static final String ISSUER = "Kavach";
    static final int MAX_FAILED_CODES = 5;
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(5);

    private final TotpProvider totpProvider;
    private final VaultUserRepository userRepository;
    private final EncryptionService encryptionService;
    private final SessionKeyStore sessionKeyStore;
    private final MasterKeyLock masterKeyLock;

    // Unconfirmed secrets waiting for the user to scan the QR code and submit a valid code.
    // Keyed by username. Cleared on confirm or server restart (setup is a one-time wizard step).
    private final ConcurrentHashMap<String, String> pendingSecrets = new ConcurrentHashMap<>();

    // Time step of the last code accepted per username (replay protection).
    private final ConcurrentHashMap<String, Long> lastAcceptedStep = new ConcurrentHashMap<>();

    // Timestamps (millis) of recent failed codes per username, guarded by synchronizing on the deque.
    private final ConcurrentHashMap<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    private final Clock clock;

    @Autowired
    public TotpService(TotpProvider totpProvider,
                       VaultUserRepository userRepository,
                       EncryptionService encryptionService,
                       SessionKeyStore sessionKeyStore,
                       MasterKeyLock masterKeyLock) {
        this(totpProvider, userRepository, encryptionService, sessionKeyStore, masterKeyLock, Clock.systemUTC());
    }

    TotpService(TotpProvider totpProvider,
                VaultUserRepository userRepository,
                EncryptionService encryptionService,
                SessionKeyStore sessionKeyStore,
                MasterKeyLock masterKeyLock,
                Clock clock) {
        this.masterKeyLock = masterKeyLock;
        this.clock = clock;
        this.totpProvider = totpProvider;
        this.userRepository = userRepository;
        this.encryptionService = encryptionService;
        this.sessionKeyStore = sessionKeyStore;
    }

    public TotpSetupResponse initiateSetup(String username) {
        VaultUser user = loadUser(username);
        String secret = totpProvider.generateSecret();
        pendingSecrets.put(username, secret);
        String qrCodeUri = totpProvider.getQrCodeUri(secret, user.getEmail(), ISSUER);
        return new TotpSetupResponse(secret, qrCodeUri);
    }

    public void confirmSetup(String code, String username) {
        String secret = pendingSecrets.get(username);
        if (secret == null) {
            throw new InvalidOtpException();
        }
        if (!checkCode(secret, code, username)) {
            throw new InvalidOtpException();
        }
        pendingSecrets.remove(username);

        // The secret is stored wrapped under the master key: hold the key stable until it is
        // saved, so a concurrent master password change cannot leave it under the old key.
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            VaultUser user = loadUser(username);
            SecretKey masterKey = sessionKeyStore.getKey();
            byte[] plain = secret.getBytes(StandardCharsets.UTF_8);
            try {
                user.setTotpSecretEncrypted(encryptionService.encrypt(plain, masterKey));
            } finally {
                java.util.Arrays.fill(plain, (byte) 0);
            }
            userRepository.save(user);
        } finally {
            keyLock.unlock();
        }
    }

    public boolean isValidCode(String code, String username) {
        VaultUser user = loadUser(username);
        if (user.getTotpSecretEncrypted() == null) {
            return false;
        }
        SecretKey masterKey = sessionKeyStore.getKey();
        byte[] secretBytes = encryptionService.decrypt(user.getTotpSecretEncrypted(), masterKey);
        String secret = new String(secretBytes, StandardCharsets.UTF_8);
        return checkCode(secret, code, username);
    }

    /**
     * Reserves one failure slot (throwing when none is left), validates the code, and on
     * success releases the slot, resets the failures and records the accepted time step.
     * Reserving before validating keeps parallel guesses within the limit.
     */
    private boolean checkCode(String secret, String code, String username) {
        Deque<Long> recent = failures.computeIfAbsent(username, u -> new ArrayDeque<>());
        reserveFailureSlot(recent);

        OptionalLong step = totpProvider.findMatchingTimeStep(secret, code);
        if (step.isPresent()) {
            if (acceptStep(username, step.getAsLong())) {
                synchronized (recent) {
                    recent.clear();
                }
                return true;
            }
            // The user's own valid code, submitted again: not a guess, so it costs no failure slot.
            synchronized (recent) {
                recent.pollLast();
            }
            throw new CodeAlreadyUsedException();
        }
        return false;
    }

    private void reserveFailureSlot(Deque<Long> recent) {
        long now = clock.millis();
        synchronized (recent) {
            while (!recent.isEmpty() && now - recent.peekFirst() >= FAILURE_WINDOW.toMillis()) {
                recent.pollFirst();
            }
            if (recent.size() >= MAX_FAILED_CODES) {
                throw new TooManyCodeAttemptsException();
            }
            recent.addLast(now);
        }
    }

    /** Atomically accepts the step only if it is newer than the last accepted one. */
    private boolean acceptStep(String username, long step) {
        boolean[] accepted = {false};
        lastAcceptedStep.compute(username, (u, previous) -> {
            if (previous != null && step <= previous) {
                return previous;
            }
            accepted[0] = true;
            return step;
        });
        return accepted[0];
    }

    private VaultUser loadUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("User not found: " + username));
    }
}
