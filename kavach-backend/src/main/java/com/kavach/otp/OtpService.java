package com.kavach.otp;

import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import com.kavach.event.AuditEvent;
import com.kavach.exception.CredentialNotFoundException;
import com.kavach.exception.InvalidOtpException;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import com.kavach.totp.TotpService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.locks.Lock;

@Service
public class OtpService {

    private final CredentialRepository credentialRepository;
    private final VaultUserRepository userRepository;
    private final TotpService totpService;
    private final EncryptionService encryptionService;
    private final SessionKeyStore sessionKeyStore;
    private final ApplicationEventPublisher eventPublisher;
    private final MasterKeyLock masterKeyLock;

    public OtpService(CredentialRepository credentialRepository,
                      VaultUserRepository userRepository,
                      TotpService totpService,
                      EncryptionService encryptionService,
                      SessionKeyStore sessionKeyStore,
                      ApplicationEventPublisher eventPublisher,
                      MasterKeyLock masterKeyLock) {
        this.credentialRepository = credentialRepository;
        this.userRepository = userRepository;
        this.totpService = totpService;
        this.encryptionService = encryptionService;
        this.sessionKeyStore = sessionKeyStore;
        this.eventPublisher = eventPublisher;
        this.masterKeyLock = masterKeyLock;
    }

    /**
     * Decrypts one credential's password after checking the authenticator code.
     *
     * Holds the MasterKeyLock read lock from loading the row to the last decrypt, so a
     * master-password change cannot re-wrap the DEK and swap the session key in between
     * (which would make the decrypt fail). This method opens no transaction, so taking the
     * lock first keeps the lock-before-connection order.
     *
     * The DEK and the decrypted bytes are zeroed before returning. The returned String is the
     * one copy that cannot be: the response body is JSON text, so the password has to become a
     * String for Jackson to write it.
     */
    public String reveal(Long credentialId, String code, String username) {
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            VaultUser user = loadUser(username);
            Credential credential = findOwnedCredential(credentialId, user);

            if (!totpService.isValidCode(code, username)) {
                throw new InvalidOtpException();
            }

            SecretKey masterKey = sessionKeyStore.getKey();
            byte[] dek = null;
            byte[] plaintext = null;
            try {
                dek = encryptionService.decrypt(credential.getDekEncrypted(), masterKey);
                SecretKey dekKey = encryptionService.bytesToKey(dek);
                plaintext = encryptionService.decrypt(credential.getEncryptedPassword(), dekKey);
                String password = new String(plaintext, StandardCharsets.UTF_8);
                eventPublisher.publishEvent(new AuditEvent(user, AuditAction.VIEW, null));
                return password;
            } finally {
                if (dek != null) Arrays.fill(dek, (byte) 0);
                if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
            }
        } finally {
            keyLock.unlock();
        }
    }

    private VaultUser loadUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + username));
    }

    private Credential findOwnedCredential(Long id, VaultUser user) {
        Credential credential = credentialRepository.findById(id)
                .orElseThrow(() -> new CredentialNotFoundException(id));
        if (!credential.getUser().getId().equals(user.getId())) {
            throw new CredentialNotFoundException(id);
        }
        return credential;
    }
}
