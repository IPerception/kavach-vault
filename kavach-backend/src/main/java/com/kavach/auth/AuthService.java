package com.kavach.auth;

import com.kavach.credential.ItemTextConversion;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.Document;
import com.kavach.domain.VaultUser;
import com.kavach.dto.request.ChangePasswordRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.event.AuditEvent;
import com.kavach.exception.InvalidCredentialsException;
import com.kavach.exception.VaultAlreadyInitializedException;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.Lock;

@Service
public class AuthService {

    private final VaultUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final KeyDerivationService keyDerivationService;
    private final SessionKeyStore sessionKeyStore;
    private final ApplicationEventPublisher eventPublisher;
    private final CredentialRepository credentialRepository;
    private final EncryptionService encryptionService;
    private final DocumentRepository documentRepository;
    private final MasterKeyLock masterKeyLock;
    private final TransactionTemplate transactionTemplate;
    private final ItemTextConversion itemTextConversion;

    public AuthService(VaultUserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       KeyDerivationService keyDerivationService,
                       SessionKeyStore sessionKeyStore,
                       ApplicationEventPublisher eventPublisher,
                       CredentialRepository credentialRepository,
                       EncryptionService encryptionService,
                       DocumentRepository documentRepository,
                       MasterKeyLock masterKeyLock,
                       TransactionTemplate transactionTemplate,
                       ItemTextConversion itemTextConversion) {
        this.itemTextConversion = itemTextConversion;
        this.masterKeyLock = masterKeyLock;
        this.transactionTemplate = transactionTemplate;
        this.documentRepository = documentRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.keyDerivationService = keyDerivationService;
        this.sessionKeyStore = sessionKeyStore;
        this.eventPublisher = eventPublisher;
        this.credentialRepository = credentialRepository;
        this.encryptionService = encryptionService;
    }

    public void register(RegisterRequest request) {
        if (userRepository.count() > 0) {
            throw new VaultAlreadyInitializedException();
        }
        byte[] salt = keyDerivationService.generateSalt();
        VaultUser user = VaultUser.builder()
                .username(request.getUsername())
                .email(request.getEmail())
                .masterPasswordHash(passwordEncoder.encode(request.getPassword()))
                .pbkdf2Salt(salt)
                .createdAt(LocalDateTime.now())
                // Nothing was ever stored in plain columns, so there is nothing to scrub.
                .plaintextScrubbed(true)
                .build();
        userRepository.save(user);
    }

    public VaultUser login(LoginRequest request, String ipAddress) {
        VaultUser user = userRepository.findByUsername(request.getUsername())
                .orElseThrow(InvalidCredentialsException::new);

        if (!passwordEncoder.matches(request.getPassword(), user.getMasterPasswordHash())) {
            eventPublisher.publishEvent(new AuditEvent(user, AuditAction.LOGIN_FAILED, ipAddress));
            throw new InvalidCredentialsException();
        }

        byte[] keyBytes = keyDerivationService.deriveKey(request.getPassword(), user.getPbkdf2Salt());
        try {
            SecretKey masterKey = new SecretKeySpec(keyBytes, "AES");
            // A vault from before item text was encrypted is converted here, with the password
            // just verified and before any session exists. If it fails nothing was changed, no
            // session starts and no LOGIN_FAILED is recorded: the password was right.
            itemTextConversion.convertPending(user.getId(), masterKey);
            sessionKeyStore.startSession(masterKey);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }

        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.LOGIN, ipAddress));
        return user;
    }

    public void logout(String ipAddress) {
        sessionKeyStore.clear();
    }

    public boolean isVaultInitialized() {
        return userRepository.count() > 0;
    }

    /**
     * A stable, non-secret id for this vault, so the lock screen remembers the username per
     * vault instead of per browser origin: several vaults (a test data dir, a reset vault) can
     * be served from the same https://localhost:8080. Derived rather than stored: SHA-256 over
     * the vault user's row id and creation time, truncated. It changes when the vault is
     * reset and reveals nothing about the user.
     */
    public java.util.Optional<String> vaultId() {
        return userRepository.findFirstByOrderByIdAsc().map(user -> {
            try {
                byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(
                        ("kavach-vault:" + user.getId() + ":" + user.getCreatedAt())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return java.util.HexFormat.of().formatHex(digest, 0, 16);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        });
    }

    /**
     * Every value encrypted directly under the master key is re-wrapped here in ONE
     * transaction: credential DEKs, document DEKs, the TOTP secret and the item-title key.
     * (Item text and titles are under the item DEKs, so they are not touched.) A feature that adds
     * another such value must re-wrap it here and extend the real-crypto test.
     *
     * The master-key write lock is taken first and the transaction opened inside it: uploads
     * and renames hold the read lock while they hold a database connection, so the order
     * must never be reversed (the pool has a single connection).
     */
    public void changePassword(ChangePasswordRequest request, String username) {
        Lock keyLock = masterKeyLock.writeLock();
        keyLock.lock();
        try {
            transactionTemplate.executeWithoutResult(status -> rewrapVault(request, username));
        } finally {
            keyLock.unlock();
        }
    }

    private void rewrapVault(ChangePasswordRequest request, String username) {
        VaultUser user = userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found"));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getMasterPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        byte[] oldKeyBytes = keyDerivationService.deriveKey(request.getCurrentPassword(), user.getPbkdf2Salt());
        byte[] newSalt = keyDerivationService.generateSalt();
        byte[] newKeyBytes = keyDerivationService.deriveKey(request.getNewPassword(), newSalt);

        try {
            SecretKey oldMasterKey = new SecretKeySpec(oldKeyBytes, "AES");
            SecretKey newMasterKey = new SecretKeySpec(newKeyBytes, "AES");

            List<Credential> credentials = credentialRepository.findAllByUser(user);
            for (Credential credential : credentials) {
                byte[] dek = encryptionService.decrypt(credential.getDekEncrypted(), oldMasterKey);
                try {
                    credential.setDekEncrypted(encryptionService.encrypt(dek, newMasterKey));
                } finally {
                    Arrays.fill(dek, (byte) 0);
                }
            }
            credentialRepository.saveAll(credentials);

            // Documents: only the wrapped DEK changes; titles and .kvdoc files stay as they are.
            List<Document> documents = documentRepository.findByUserIdOrderByUpdatedAtDesc(user.getId());
            for (Document document : documents) {
                byte[] dek = encryptionService.decrypt(document.getDekEncrypted(), oldMasterKey);
                try {
                    document.setDekEncrypted(encryptionService.encrypt(dek, newMasterKey));
                } finally {
                    Arrays.fill(dek, (byte) 0);
                }
            }
            documentRepository.saveAll(documents);

            // The TOTP secret is encrypted directly under the master key (TotpService), so it
            // must be re-wrapped too, or every reveal fails to decrypt it after the change.
            // Every value encrypted under the master key has to be re-wrapped here.
            byte[] totpEncrypted = user.getTotpSecretEncrypted();
            if (totpEncrypted != null) {
                byte[] totpSecret = encryptionService.decrypt(totpEncrypted, oldMasterKey);
                try {
                    user.setTotpSecretEncrypted(encryptionService.encrypt(totpSecret, newMasterKey));
                } finally {
                    Arrays.fill(totpSecret, (byte) 0);
                }
            }

            // So is the key that makes the title MACs (VaultUser.titleKeyEncrypted): only its
            // wrapping changes, never the key, so the stored MACs stay valid.
            byte[] titleKeyEncrypted = user.getTitleKeyEncrypted();
            if (titleKeyEncrypted != null) {
                byte[] titleKey = encryptionService.decrypt(titleKeyEncrypted, oldMasterKey);
                try {
                    user.setTitleKeyEncrypted(encryptionService.encrypt(titleKey, newMasterKey));
                } finally {
                    Arrays.fill(titleKey, (byte) 0);
                }
            }

            user.setMasterPasswordHash(passwordEncoder.encode(request.getNewPassword()));
            user.setPbkdf2Salt(newSalt);
            userRepository.save(user);

            sessionKeyStore.storeKey(newMasterKey);
        } finally {
            Arrays.fill(oldKeyBytes, (byte) 0);
            Arrays.fill(newKeyBytes, (byte) 0);
        }
    }
}
