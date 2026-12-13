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
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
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
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.stream.Collectors;

@Service
public class CredentialService {

    private final CredentialRepository credentialRepository;
    private final VaultUserRepository userRepository;
    private final EncryptionService encryptionService;
    private final SessionKeyStore sessionKeyStore;
    private final CredentialMapper credentialMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final HibpService hibpService;
    private final MasterKeyLock masterKeyLock;
    private final TransactionTemplate transactionTemplate;

    public CredentialService(CredentialRepository credentialRepository,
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
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();

        byte[] dek = encryptionService.generateDek();
        SecretKey dekKey = encryptionService.bytesToKey(dek);
        byte[] encryptedPassword = encryptionService.encrypt(request.getPassword().getBytes(), dekKey);
        byte[] dekEncrypted = encryptionService.encrypt(dek, masterKey);

        Credential credential = Credential.builder()
                .user(user)
                .purpose(request.getPurpose())
                .username(request.getUsername() != null ? request.getUsername() : "")
                .url(request.getUrl())
                .notes(request.getNotes())
                .tags(joinTags(request.getTags()))
                .credentialType("PASSWORD")
                .favourite(favourite)
                .encryptedPassword(encryptedPassword)
                .dekEncrypted(dekEncrypted)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .passwordChangedAt(effectivePasswordAge(passwordChangedAt))
                .build();

        try {
            credential = credentialRepository.save(credential);
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateCredentialException(request.getPurpose());
        }

        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.CREATE, null));
        return credentialMapper.toSummaryDto(credential);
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
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();

        byte[] dek = encryptionService.generateDek();
        SecretKey dekKey = encryptionService.bytesToKey(dek);
        byte[] encryptedBody = encryptionService.encrypt(request.getBody().getBytes(), dekKey);
        byte[] dekEncrypted = encryptionService.encrypt(dek, masterKey);

        Credential credential = Credential.builder()
                .user(user)
                .purpose(request.getTitle())
                .username("")
                .tags(joinTags(request.getTags()))
                .credentialType("NOTE")
                .favourite(favourite)
                .encryptedPassword(encryptedBody)
                .dekEncrypted(dekEncrypted)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .passwordChangedAt(effectivePasswordAge(passwordChangedAt))
                .build();

        try {
            credential = credentialRepository.save(credential);
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateCredentialException(request.getTitle());
        }

        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.CREATE, null));
        return credentialMapper.toSummaryDto(credential);
    }

    @Transactional
    public CredentialSummaryDto toggleFavourite(Long id, String username) {
        VaultUser user = loadUser(username);
        Credential credential = findOwnedCredential(id, user);
        credential.setFavourite(!credential.isFavourite());
        // Deliberately leaves updatedAt alone: it drives password-age warnings (expiry
        // banner, "need attention"), and starring is not a change to the credential.
        credential = credentialRepository.save(credential);
        return credentialMapper.toSummaryDto(credential);
    }

    public List<CredentialSummaryDto> list(String username) {
        VaultUser user = loadUser(username);
        List<Credential> credentials = credentialRepository.findAllByUser(user);
        return credentialMapper.toSummaryDtoList(credentials);
    }

    public CredentialSummaryDto update(Long id, UpdateCredentialRequest request, String username) {
        return withMasterKeyStable(() -> transactionTemplate.execute(status -> updateRow(id, request, username)));
    }

    private CredentialSummaryDto updateRow(Long id, UpdateCredentialRequest request, String username) {
        VaultUser user = loadUser(username);
        Credential credential = findOwnedCredential(id, user);

        credential.setUsername(request.getUsername() != null ? request.getUsername() : "");
        credential.setUrl(request.getUrl());
        credential.setNotes(request.getNotes());
        credential.setTags(joinTags(request.getTags()));

        LocalDateTime now = LocalDateTime.now();
        if (request.getPassword() != null && !request.getPassword().isBlank()) {
            SecretKey masterKey = sessionKeyStore.getKey();
            byte[] newPassword = request.getPassword().getBytes();
            try {
                // Re-typing the current password must not reset its age.
                if (passwordDiffers(credential, newPassword, masterKey)) {
                    credential.setPasswordChangedAt(now);
                }
                byte[] dek = encryptionService.generateDek();
                SecretKey dekKey = encryptionService.bytesToKey(dek);
                byte[] encryptedPassword = encryptionService.encrypt(newPassword, dekKey);
                byte[] dekEncrypted = encryptionService.encrypt(dek, masterKey);
                credential.setEncryptedPassword(encryptedPassword);
                credential.setDekEncrypted(dekEncrypted);
            } finally {
                Arrays.fill(newPassword, (byte) 0);
            }
        }

        credential.setUpdatedAt(now);

        credential = credentialRepository.save(credential);
        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.UPDATE, null));
        return credentialMapper.toSummaryDto(credential);
    }

    @Transactional
    public void delete(Long id, String username) {
        VaultUser user = loadUser(username);
        Credential credential = findOwnedCredential(id, user);
        credentialRepository.delete(credential);
        eventPublisher.publishEvent(new AuditEvent(user, AuditAction.DELETE, null));
    }

    public List<CredentialHealthDto> healthReport(String username) {
        VaultUser user = loadUser(username);
        SecretKey masterKey = sessionKeyStore.getKey();
        List<Credential> credentials = credentialRepository.findAllByUser(user).stream()
                .filter(c -> !"NOTE".equals(c.getCredentialType()))
                .toList();

        // Decrypt each password and compute a SHA-256 hash for duplicate detection.
        // Hashes are never sent to the client -- only the duplicate flag is.
        Map<Long, byte[]> decrypted = new HashMap<>();
        Map<String, List<Long>> hashGroups = new HashMap<>();

        for (Credential c : credentials) {
            byte[] dek = encryptionService.decrypt(c.getDekEncrypted(), masterKey);
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            byte[] pw = encryptionService.decrypt(c.getEncryptedPassword(), dekKey);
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
                    .purpose(c.getPurpose())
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
            Arrays.fill(dek, (byte) 0);

            int count = hibpService.countBreaches(pw);
            Arrays.fill(pw, (byte) 0);

            results.add(BreachCheckResult.builder()
                    .id(c.getId())
                    .purpose(c.getPurpose())
                    .breached(count > 0)
                    .count(count)
                    .build());
        }
        return results;
    }

    /**
     * Runs a create / update with the master-key read lock held from before the key is fetched
     * until the transaction has committed, so a concurrent master password change cannot
     * leave a DEK wrapped under the old key. The lock is taken BEFORE the transaction opens
     * (see MasterKeyLock).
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

    private boolean passwordDiffers(Credential credential, byte[] newPassword, SecretKey masterKey) {
        byte[] dek = null;
        byte[] current = null;
        try {
            dek = encryptionService.decrypt(credential.getDekEncrypted(), masterKey);
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            current = encryptionService.decrypt(credential.getEncryptedPassword(), dekKey);
            return !MessageDigest.isEqual(current, newPassword);
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (current != null) Arrays.fill(current, (byte) 0);
        }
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

    private String joinTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) return null;
        return tags.stream().map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.joining(","));
    }
}
