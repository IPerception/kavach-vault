package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import com.kavach.dto.BreachCheckResult;
import com.kavach.dto.CredentialHealthDto;
import com.kavach.dto.CredentialSummaryDto;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.CreateNoteRequest;
import com.kavach.dto.request.UpdateCredentialRequest;
import com.kavach.event.AuditEvent;
import com.kavach.exception.CredentialNotFoundException;
import com.kavach.exception.DuplicateCredentialException;
import com.kavach.mapper.CredentialMapper;
import com.kavach.repository.CredentialPlainRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.SecretKey;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.Lock;

@Service
public class CredentialService {

    private static final Logger log = LoggerFactory.getLogger(CredentialService.class);

    private final CredentialRepository credentialRepository;
    private final CredentialPlainRepository credentialPlainRepository;
    private final ItemDetailsCipher itemDetailsCipher;
    private final VaultUserRepository userRepository;
    private final EncryptionService encryptionService;
    private final SessionKeyStore sessionKeyStore;
    private final CredentialMapper credentialMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final HibpService hibpService;
    private final MasterKeyLock masterKeyLock;
    private final TransactionTemplate transactionTemplate;

    public CredentialService(CredentialRepository credentialRepository,
                             CredentialPlainRepository credentialPlainRepository,
                             ItemDetailsCipher itemDetailsCipher,
                             VaultUserRepository userRepository,
                             EncryptionService encryptionService,
                             SessionKeyStore sessionKeyStore,
                             CredentialMapper credentialMapper,
                             ApplicationEventPublisher eventPublisher,
                             HibpService hibpService,
                             MasterKeyLock masterKeyLock,
                             TransactionTemplate transactionTemplate) {
        this.masterKeyLock = masterKeyLock;
        this.transactionTemplate = transactionTemplate;
        this.credentialRepository = credentialRepository;
        this.credentialPlainRepository = credentialPlainRepository;
        this.itemDetailsCipher = itemDetailsCipher;
        this.userRepository = userRepository;
        this.encryptionService = encryptionService;
        this.sessionKeyStore = sessionKeyStore;
        this.credentialMapper = credentialMapper;
        this.eventPublisher = eventPublisher;
        this.hibpService = hibpService;
    }

    public CredentialSummaryDto create(CreateCredentialRequest request, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(
                status -> createRow(request, username, false, null)));
    }

    /**
     * Creates a credential from an export file, keeping its favourite flag and password age.
     * A missing or future date means "now".
     */
    CredentialSummaryDto createImported(CreateCredentialRequest request, boolean favourite,
                                        LocalDateTime passwordChangedAt, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(
                status -> createRow(request, username, favourite, passwordChangedAt)));
    }

    private CredentialSummaryDto createRow(CreateCredentialRequest request, String username,
                                           boolean favourite, LocalDateTime passwordChangedAt) {
        ItemDetails details = new ItemDetails(request.getPurpose(),
                request.getUsername() != null ? request.getUsername() : "",
                request.getUrl(), request.getNotes(), ItemDetails.cleanTags(request.getTags()));
        return saveNew(username, details, "PASSWORD", request.getPassword(), favourite, passwordChangedAt);
    }

    public CredentialSummaryDto createNote(CreateNoteRequest request, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(
                status -> createNoteRow(request, username, false, null)));
    }

    /** Note counterpart of {@link #createImported}. */
    CredentialSummaryDto createImportedNote(CreateNoteRequest request, boolean favourite,
                                            LocalDateTime passwordChangedAt, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(
                status -> createNoteRow(request, username, favourite, passwordChangedAt)));
    }

    private CredentialSummaryDto createNoteRow(CreateNoteRequest request, String username,
                                               boolean favourite, LocalDateTime passwordChangedAt) {
        ItemDetails details = new ItemDetails(request.getTitle(), "", null, null,
                ItemDetails.cleanTags(request.getTags()));
        return saveNew(username, details, "NOTE", request.getBody(), favourite, passwordChangedAt);
    }

    /**
     * Inserts one item: the secret (password or note body) and the item text are each sealed
     * under a fresh DEK, which is wrapped by the master key. The title MAC keeps titles unique
     * (passwords and notes share one title space, as they always have).
     */
    private CredentialSummaryDto saveNew(String username, ItemDetails details, String type, String secret,
                                         boolean favourite, LocalDateTime passwordChangedAt) {
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();

        byte[] dek = encryptionService.generateDek();
        byte[] secretBytes = secret.getBytes();
        byte[] titleKey = null;
        try {
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] encryptedSecret = encryptionService.encrypt(secretBytes, dekKey);
            byte[] detailsEncrypted = itemDetailsCipher.seal(details, dekKey);
            byte[] dekEncrypted = encryptionService.encrypt(dek, masterKey);

            boolean hadTitleKey = user.getTitleKeyEncrypted() != null;
            titleKey = itemDetailsCipher.titleKey(user, masterKey);
            if (!hadTitleKey) {
                userRepository.save(user);
            }

            Credential credential = Credential.builder()
                    .user(user)
                    .detailsEncrypted(detailsEncrypted)
                    .titleMac(itemDetailsCipher.titleMac(titleKey, details.title()))
                    .credentialType(type)
                    .favourite(favourite)
                    .encryptedPassword(encryptedSecret)
                    .dekEncrypted(dekEncrypted)
                    .createdAt(LocalDateTime.now())
                    .updatedAt(LocalDateTime.now())
                    .passwordChangedAt(effectivePasswordAge(passwordChangedAt))
                    .build();

            try {
                credential = credentialRepository.save(credential);
            } catch (DataIntegrityViolationException e) {
                throw new DuplicateCredentialException(details.title());
            }

            eventPublisher.publishEvent(new AuditEvent(user, AuditAction.CREATE, null));
            return credentialMapper.toSummaryDto(credential, details);
        } finally {
            Arrays.fill(dek, (byte) 0);
            Arrays.fill(secretBytes, (byte) 0);
            if (titleKey != null) Arrays.fill(titleKey, (byte) 0);
        }
    }

    public CredentialSummaryDto toggleFavourite(Long id, String username) {
        // The DTO carries the item text, so the master key is needed: hold it stable.
        return withMasterKeyStable(() -> transactionTemplate.execute(status -> {
            VaultUser user = loadUser(username);
            Credential credential = findOwnedCredential(id, user);
            credential.setFavourite(!credential.isFavourite());
            // Deliberately leaves updatedAt alone: it drives password-age warnings (expiry
            // banner, "need attention"), and starring is not a change to the credential.
            credential = credentialRepository.save(credential);
            return toSummary(credential, sessionKeyStore.getKey());
        }));
    }

    public List<CredentialSummaryDto> list(String username) {
        // Key fetch and decryption under the read lock, so a master password change cannot
        // swap the key halfway through the list (see MasterKeyLock). No transaction is open.
        return withMasterKeyStable(() -> {
            VaultUser user = loadUser(username);
            SecretKey masterKey = sessionKeyStore.getKey();
            return credentialRepository.findAllByUser(user).stream()
                    .map(credential -> toSummary(credential, masterKey))
                    .toList();
        });
    }

    public CredentialSummaryDto update(Long id, UpdateCredentialRequest request, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(status -> updateRow(id, request, username)));
    }

    private CredentialSummaryDto updateRow(Long id, UpdateCredentialRequest request, String username) {
        VaultUser user = loadUser(username);
        Credential credential = findOwnedCredential(id, user);
        SecretKey masterKey = sessionKeyStore.getKey();

        if (credential.getDetailsEncrypted() == null) {
            // Still waiting in credential_plain (its key never opened): nothing to edit safely.
            throw new CryptoException("Item " + id + " cannot be decrypted");
        }

        LocalDateTime now = LocalDateTime.now();
        byte[] oldDek = encryptionService.decrypt(credential.getDekEncrypted(), masterKey);
        byte[] newDek = null;
        try {
            SecretKey oldDekKey = encryptionService.bytesToKey(oldDek);
            // The title cannot be changed (it is part of the unique key), so it is carried over.
            ItemDetails old = itemDetailsCipher.open(credential.getDetailsEncrypted(), oldDekKey);
            ItemDetails updated = new ItemDetails(old.title(),
                    request.getUsername() != null ? request.getUsername() : "",
                    request.getUrl(), request.getNotes(), ItemDetails.cleanTags(request.getTags()));

            // The text is sealed under whichever DEK the row ends up with.
            SecretKey sealKey = oldDekKey;
            if (request.getPassword() != null && !request.getPassword().isBlank()) {
                byte[] newPassword = request.getPassword().getBytes();
                try {
                    // Re-typing the current password must not reset its age.
                    if (passwordDiffers(credential, newPassword, oldDekKey)) {
                        credential.setPasswordChangedAt(now);
                    }
                    newDek = encryptionService.generateDek();
                    SecretKey newDekKey = encryptionService.bytesToKey(newDek);
                    credential.setEncryptedPassword(encryptionService.encrypt(newPassword, newDekKey));
                    credential.setDekEncrypted(encryptionService.encrypt(newDek, masterKey));
                    sealKey = newDekKey;
                } finally {
                    Arrays.fill(newPassword, (byte) 0);
                }
            }
            credential.setDetailsEncrypted(itemDetailsCipher.seal(updated, sealKey));
            credential.setUpdatedAt(now);

            credential = credentialRepository.save(credential);
            eventPublisher.publishEvent(new AuditEvent(user, AuditAction.UPDATE, null));
            return credentialMapper.toSummaryDto(credential, updated);
        } finally {
            Arrays.fill(oldDek, (byte) 0);
            if (newDek != null) Arrays.fill(newDek, (byte) 0);
        }
    }

    @Transactional
    public void delete(Long id, String username) {
        VaultUser user = loadUser(username);
        Credential credential = findOwnedCredential(id, user);
        credentialRepository.delete(credential);
        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.DELETE, null));
    }

    public List<CredentialHealthDto> healthReport(String username) {
        // Read lock around the key fetch and every decryption (see MasterKeyLock).
        return withMasterKeyStable(() -> buildHealthReport(username));
    }

    private List<CredentialHealthDto> buildHealthReport(String username) {
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();
        List<Credential> credentials = credentialRepository.findAllByUser(user).stream()
                .filter(c -> !"NOTE".equals(c.getCredentialType()))
                .toList();

        // Decrypt each password and compute a SHA-256 hash for duplicate detection.
        // Hashes are never sent to the client -- only the duplicate flag is.
        Map<Long, byte[]> decrypted = new HashMap<>();
        Map<Long, String> titles = new HashMap<>();
        Map<String, List<Long>> hashGroups = new HashMap<>();

        for (Credential c : credentials) {
            byte[] dek = encryptionService.decrypt(c.getDekEncrypted(), masterKey);
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] pw = encryptionService.decrypt(c.getEncryptedPassword(), dekKey);
            titles.put(c.getId(), detailsUnderDek(c, dekKey).title());
            Arrays.fill(dek, (byte) 0);

            String hash = sha256Hex(pw);
            decrypted.put(c.getId(), pw);
            hashGroups.computeIfAbsent(hash, k -> new ArrayList<>()).add(c.getId());
        }

        Set<Long> duplicateIds = new HashSet<>();
        for (List<Long> ids : hashGroups.values()) {
            if (ids.size() > 1) duplicateIds.addAll(ids);
        }

        List<CredentialHealthDto> report = new ArrayList<>();
        for (Credential c : credentials) {
            byte[] pw = decrypted.get(c.getId());
            int score = scorePassword(pw);
            Arrays.fill(pw, (byte) 0);

            report.add(CredentialHealthDto.builder()
                    .id(c.getId())
                    .purpose(titles.get(c.getId()))
                    .strengthScore(score)
                    .strengthLabel(strengthLabel(score))
                    .duplicate(duplicateIds.contains(c.getId()))
                    .updatedAt(c.getUpdatedAt())
                    .passwordChangedAt(c.getPasswordChangedAt())
                    .build());
        }
        return report;
    }

    public List<BreachCheckResult> checkBreaches(String username) {
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();
        List<Credential> credentials = credentialRepository.findAllByUser(user).stream()
                .filter(c -> !"NOTE".equals(c.getCredentialType()))
                .toList();

        List<BreachCheckResult> results = new ArrayList<>();
        for (Credential c : credentials) {
            byte[] dek = encryptionService.decrypt(c.getDekEncrypted(), masterKey);
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] pw = encryptionService.decrypt(c.getEncryptedPassword(), dekKey);
            String title = detailsUnderDek(c, dekKey).title();
            Arrays.fill(dek, (byte) 0);

            int count = hibpService.countBreaches(pw);
            Arrays.fill(pw, (byte) 0);

            results.add(BreachCheckResult.builder()
                    .id(c.getId())
                    .purpose(title)
                    .breached(count > 0)
                    .count(count)
                    .build());
        }
        return results;
    }

    /**
     * Runs an action with the master-key read lock held from before the key is fetched
     * until the transaction has committed (or the reading is done), so a concurrent master
     * password change cannot leave a DEK wrapped under the old key or swap the key under a
     * decryption. The lock is taken BEFORE the transaction opens (see MasterKeyLock).
     */
    private <T> T withMasterKeyStable(java.util.function.Supplier<T> action) {
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            return action.get();
        } finally {
            keyLock.unlock();
        }
    }

    /** A missing or future date (a damaged or hand-edited file) counts as "changed now". */
    private static LocalDateTime effectivePasswordAge(LocalDateTime requested) {
        LocalDateTime now = LocalDateTime.now();
        return requested == null || requested.isAfter(now) ? now : requested;
    }

    private boolean passwordDiffers(Credential credential, byte[] newPassword, SecretKey dekKey) {
        byte[] current = null;
        try {
            current = encryptionService.decrypt(credential.getEncryptedPassword(), dekKey);
            return !MessageDigest.isEqual(current, newPassword);
        } finally {
            if (current != null) Arrays.fill(current, (byte) 0);
        }
    }

    private CredentialSummaryDto toSummary(Credential credential, SecretKey masterKey) {
        return credentialMapper.toSummaryDto(credential, detailsUnderMaster(credential, masterKey));
    }

    /** The item text, unwrapping the DEK first. Never throws for an item that cannot be opened. */
    private ItemDetails detailsUnderMaster(Credential credential, SecretKey masterKey) {
        if (credential.getDetailsEncrypted() == null) {
            return heldDetails(credential).orElseGet(ItemDetails::unreadable);
        }
        byte[] dek = null;
        try {
            dek = encryptionService.decrypt(credential.getDekEncrypted(), masterKey);
            return itemDetailsCipher.open(credential.getDetailsEncrypted(), encryptionService.bytesToKey(dek));
        } catch (CryptoException | IllegalArgumentException e) {
            // Never log the text or key material, only the id.
            log.warn("Item {} cannot be decrypted; listing it as unreadable", credential.getId());
            return ItemDetails.unreadable();
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }

    /** Like {@link #detailsUnderMaster} for a caller that has already unwrapped the DEK. */
    private ItemDetails detailsUnderDek(Credential credential, SecretKey dekKey) {
        if (credential.getDetailsEncrypted() == null) {
            return heldDetails(credential).orElseGet(ItemDetails::unreadable);
        }
        try {
            return itemDetailsCipher.open(credential.getDetailsEncrypted(), dekKey);
        } catch (CryptoException | IllegalArgumentException e) {
            log.warn("Item {} cannot be decrypted; listing it as unreadable", credential.getId());
            return ItemDetails.unreadable();
        }
    }

    /**
     * The text of an item that is still waiting in credential_plain, if any: an item whose key
     * never opened, so ItemTextConversion left it plain (see CredentialPlain).
     */
    Optional<ItemDetails> heldDetails(Credential credential) {
        return credentialPlainRepository.findById(credential.getId())
                .map(p -> new ItemDetails(p.getPurpose(), p.getUsername(), p.getUrl(), p.getNotes(),
                        ItemDetails.parseTags(p.getTags())));
    }

    private int scorePassword(byte[] pw) {
        int score = 0;
        if (pw.length >= 8) score++;
        if (pw.length >= 12) score++;
        boolean hasUpper = false, hasDigit = false, hasSpecial = false;
        for (byte b : pw) {
            char ch = (char) (b & 0xFF);
            if (Character.isUpperCase(ch)) hasUpper = true;
            else if (Character.isDigit(ch)) hasDigit = true;
            else if (!Character.isLetterOrDigit(ch)) hasSpecial = true;
        }
        if (hasUpper) score++;
        if (hasDigit) score++;
        if (hasSpecial) score++;
        return Math.min(4, score);
    }

    private String strengthLabel(int score) {
        return switch (score) {
            case 0 -> "Very Weak";
            case 1 -> "Weak";
            case 2 -> "Fair";
            case 3 -> "Strong";
            default -> "Very Strong";
        };
    }

    private String sha256Hex(byte[] input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input);
            return Base64.getEncoder().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new CryptoException("SHA-256 unavailable", e);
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
