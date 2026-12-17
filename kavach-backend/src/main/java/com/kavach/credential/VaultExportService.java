package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import com.kavach.dto.ExportResponse;
import com.kavach.dto.ImportResult;
import com.kavach.dto.request.CreateCredentialRequest;
import com.kavach.dto.request.CreateNoteRequest;
import com.kavach.dto.request.ExportRequest;
import com.kavach.dto.request.ImportRequest;
import com.kavach.event.AuditEvent;
import com.kavach.exception.DuplicateCredentialException;
import com.kavach.exception.InvalidOtpException;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import com.kavach.totp.TotpService;
import com.kavach.validation.PasswordStrengthValidator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.SecretKey;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;

/**
 * Export and import of the vault's passwords and notes (documents are not included).
 *
 * Version 2 files are encrypted under a key derived from a password chosen at export time
 * plus a random salt stored in the file, so they open in any Kavach vault. Version 1 files
 * (older Kavach) were encrypted directly under the vault's master key and still import, but
 * only into the vault that made them. Documents are never part of an export; backups cover them.
 */
@Service
public class VaultExportService {

    static final int FORMAT_VERSION = 2;
    static final int MIN_ITERATIONS = 600_000;
    static final int MAX_ITERATIONS = 2_000_000;

    // One message for a wrong password and for a damaged file: they cannot be told apart, and
    // saying which would only help someone guessing passwords against a stolen file.
    static final String COULD_NOT_OPEN =
            "Could not open this file. The export password may be wrong, or the file may be damaged.";
    private static final String COULD_NOT_OPEN_V1 =
            "This file was made by an older version of Kavach and opens only in the vault that made it. "
                    + "To move passwords to another vault, export again from the original vault.";
    private static final String INVALID_FILE = "Invalid export file format";

    // 12-byte IV + 16-byte GCM tag: the smallest blob EncryptionService can produce.
    private static final int MIN_BLOB_BYTES = 28;

    private final CredentialRepository credentialRepository;
    private final VaultUserRepository userRepository;
    private final CredentialService credentialService;
    private final EncryptionService encryptionService;
    private final ItemDetailsCipher itemDetailsCipher;
    private final KeyDerivationService keyDerivationService;
    private final SessionKeyStore sessionKeyStore;
    private final TotpService totpService;
    private final MasterKeyLock masterKeyLock;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public VaultExportService(CredentialRepository credentialRepository,
                              VaultUserRepository userRepository,
                              CredentialService credentialService,
                              EncryptionService encryptionService,
                              ItemDetailsCipher itemDetailsCipher,
                              KeyDerivationService keyDerivationService,
                              SessionKeyStore sessionKeyStore,
                              TotpService totpService,
                              MasterKeyLock masterKeyLock,
                              ObjectMapper objectMapper,
                              ApplicationEventPublisher eventPublisher) {
        this.credentialRepository = credentialRepository;
        this.userRepository = userRepository;
        this.credentialService = credentialService;
        this.encryptionService = encryptionService;
        this.itemDetailsCipher = itemDetailsCipher;
        this.keyDerivationService = keyDerivationService;
        this.sessionKeyStore = sessionKeyStore;
        this.totpService = totpService;
        this.masterKeyLock = masterKeyLock;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    // --- export ---

    public ExportResponse export(ExportRequest request, String username) {
        char[] password = request.getPassword();
        byte[] derived = null;
        byte[] json = null;
        try {
            // Strength first: a weak password must not use up the single-use code.
            if (password == null || !PasswordStrengthValidator.isStrong(CharBuffer.wrap(password))) {
                throw new IllegalArgumentException("Export password must be at least 12 characters with a "
                        + "lowercase letter, an uppercase letter, a digit and a symbol.");
            }
            String code = request.getOtp();
            // The code is checked before anything is decrypted.
            if (code == null || code.isBlank() || !totpService.isValidCode(code, username)) {
                throw new InvalidOtpException();
            }

            VaultUser user = loadUser(username);
            byte[] salt = keyDerivationService.generateSalt();
            derived = keyDerivationService.deriveKey(password, salt, KeyDerivationService.ITERATIONS);

            // Key and rows must belong together: a master-password change in between would
            // leave rows that this key cannot open (see MasterKeyLock).
            Lock keyLock = masterKeyLock.readLock();
            keyLock.lock();
            try {
                json = writeEntries(credentialRepository.findAllByUser(user), sessionKeyStore.getKey());
            } finally {
                keyLock.unlock();
            }
            byte[] encrypted = encryptionService.encrypt(json, encryptionService.bytesToKey(derived));

            eventPublisher.publishEvent(new AuditEvent(user, AuditAction.VAULT_EXPORTED, null));
            return ExportResponse.builder()
                    .version(FORMAT_VERSION)
                    .kdf(KeyDerivationService.ALGORITHM)
                    .iterations(KeyDerivationService.ITERATIONS)
                    .salt(Base64.getEncoder().encodeToString(salt))
                    .data(Base64.getEncoder().encodeToString(encrypted))
                    .build();
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (derived != null) Arrays.fill(derived, (byte) 0);
            if (json != null) Arrays.fill(json, (byte) 0);
        }
    }

    /** Serialises the entries straight from decrypted bytes so passwords never become Strings here. */
    private byte[] writeEntries(List<Credential> credentials, SecretKey masterKey) {
        WipeableBuffer out = new WipeableBuffer();
        try {
            try (JsonGenerator gen = objectMapper.createGenerator(out)) {
                gen.writeStartArray();
                for (Credential c : credentials) {
                    writeEntry(gen, c, masterKey);
                }
                gen.writeEndArray();
            }
            return out.copy();
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("Export serialization failed", e);
        } finally {
            out.wipe();
        }
    }

    private void writeEntry(JsonGenerator gen, Credential c, SecretKey masterKey) {
        byte[] dek = encryptionService.decrypt(c.getDekEncrypted(), masterKey);
        byte[] pw = null;
        CharBuffer chars = null;
        try {
            SecretKey dekKey = encryptionService.bytesToKey(dek);
            pw = encryptionService.decrypt(c.getEncryptedPassword(), dekKey);
            chars = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(pw));
            // The item text opens under the same DEK as the password. An item still waiting in
            // credential_plain (its key never opened) cannot get this far: its DEK fails above.
            ItemDetails details = c.getDetailsEncrypted() != null
                    ? itemDetailsCipher.open(c.getDetailsEncrypted(), dekKey)
                    : credentialService.heldDetails(c)
                            .orElseThrow(() -> new CryptoException("Item text is not available"));

            gen.writeStartObject();
            gen.writeStringProperty("purpose", details.title());
            gen.writeStringProperty("username", details.username());
            gen.writeName("password");
            gen.writeString(chars.array(), chars.arrayOffset() + chars.position(), chars.remaining());
            gen.writeStringProperty("url", details.url());
            gen.writeStringProperty("notes", details.notes());
            // The file format is unchanged: tags stay one comma-joined string, null when none.
            gen.writeStringProperty("tags", details.tags().isEmpty() ? null : String.join(",", details.tags()));
            gen.writeStringProperty("credentialType", c.getCredentialType());
            gen.writeBooleanProperty("favourite", c.isFavourite());
            gen.writeStringProperty("passwordChangedAt",
                    c.getPasswordChangedAt() != null ? c.getPasswordChangedAt().toString() : null);
            gen.writeEndObject();
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (pw != null) Arrays.fill(pw, (byte) 0);
            if (chars != null) Arrays.fill(chars.array(), '\0');
        }
    }

    // --- import ---

    public ImportResult importVault(ImportRequest request, String username) {
        char[] password = request.getPassword();
        try {
            return switch (request.getVersion()) {
                case 1 -> importV1(request, username);
                case FORMAT_VERSION -> importV2(request, password, username);
                default -> throw new IllegalArgumentException("Unsupported export version: " + request.getVersion());
            };
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private ImportResult importV1(ImportRequest request, String username) {
        byte[] encrypted = decodeBase64(request.getData(), "data");

        // Decrypts under the session master key, so hold it stable (see MasterKeyLock).
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            SecretKey masterKey = sessionKeyStore.getKey();
            byte[] json;
            try {
                json = encryptionService.decrypt(encrypted, masterKey);
            } catch (CryptoException | IllegalArgumentException e) {
                throw new IllegalArgumentException(COULD_NOT_OPEN_V1);
            }
            return insertAll(parseEntries(json), username);
        } finally {
            keyLock.unlock();
        }
    }

    private ImportResult importV2(ImportRequest request, char[] password, String username) {
        if (!KeyDerivationService.ALGORITHM.equals(request.getKdf())) {
            throw new IllegalArgumentException("Invalid export file: unsupported key derivation");
        }
        Integer iterations = request.getIterations();
        if (iterations == null || iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("Invalid export file: unsupported iteration count");
        }
        byte[] salt = decodeBase64(request.getSalt(), "salt");
        if (salt.length != KeyDerivationService.SALT_LENGTH_BYTES) {
            throw new IllegalArgumentException("Invalid export file: salt has the wrong length");
        }
        byte[] encrypted = decodeBase64(request.getData(), "data");
        if (password == null || isBlank(password)) {
            throw new IllegalArgumentException("Enter the export password.");
        }

        // The slow derivation runs before the master-key lock is taken, so it never holds it.
        byte[] derived = null;
        byte[] json = null;
        try {
            if (encrypted.length < MIN_BLOB_BYTES) {
                throw new IllegalArgumentException(COULD_NOT_OPEN);
            }
            derived = keyDerivationService.deriveKey(password, salt, iterations);
            try {
                json = encryptionService.decrypt(encrypted, encryptionService.bytesToKey(derived));
            } catch (CryptoException | IllegalArgumentException e) {
                throw new IllegalArgumentException(COULD_NOT_OPEN);
            }
            Parsed parsed = parseEntries(json);
            return insertAll(parsed, username);
        } finally {
            if (derived != null) Arrays.fill(derived, (byte) 0);
            if (json != null) Arrays.fill(json, (byte) 0);
        }
    }

    /** Everything in the file is checked and parsed here, before a single row is written. */
    private Parsed parseEntries(byte[] json) {
        List<Object> raw;
        try {
            raw = objectMapper.readValue(json, new TypeReference<List<Object>>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException(INVALID_FILE);
        } finally {
            Arrays.fill(json, (byte) 0);
        }
        if (raw == null) {
            throw new IllegalArgumentException(INVALID_FILE);
        }

        List<ImportEntry> entries = new ArrayList<>();
        int skipped = 0;
        for (Object item : raw) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException(INVALID_FILE);
            }
            String purpose = stringField(map, "purpose");
            String entryUsername = stringField(map, "username");
            String password = stringField(map, "password");
            String url = stringField(map, "url");
            String notes = stringField(map, "notes");
            String rawTags = stringField(map, "tags");
            String type = stringField(map, "credentialType");
            Object favourite = map.get("favourite");
            if (favourite != null && !(favourite instanceof Boolean)) {
                throw new IllegalArgumentException(INVALID_FILE);
            }
            LocalDateTime changedAt = dateField(map, "passwordChangedAt");

            if (purpose == null || password == null) {
                skipped++;
                continue;
            }
            List<String> tags = rawTags != null && !rawTags.isBlank()
                    ? Arrays.stream(rawTags.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()
                    : List.of();
            entries.add(new ImportEntry(purpose, entryUsername != null ? entryUsername : "", password,
                    url != null ? url : "", notes != null ? notes : "", tags,
                    "NOTE".equals(type), Boolean.TRUE.equals(favourite), changedAt));
        }
        return new Parsed(entries, skipped);
    }

    private ImportResult insertAll(Parsed parsed, String username) {
        int imported = 0;
        int skipped = parsed.skipped();

        // Rows are wrapped under the session master key: hold it stable (see MasterKeyLock).
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            for (ImportEntry e : parsed.entries()) {
                try {
                    if (e.note()) {
                        credentialService.createImportedNote(
                                new CreateNoteRequest(e.purpose(), e.password(), e.tags()),
                                e.favourite(), e.passwordChangedAt(), username);
                    } else {
                        credentialService.createImported(
                                new CreateCredentialRequest(e.purpose(), e.username(), e.password(),
                                        e.url(), e.notes(), e.tags()),
                                e.favourite(), e.passwordChangedAt(), username);
                    }
                    imported++;
                } catch (DuplicateCredentialException | DataIntegrityViolationException ex) {
                    skipped++;
                }
            }
        } finally {
            keyLock.unlock();
        }

        eventPublisher.publishEvent(new AuditEvent(loadUser(username), AuditAction.VAULT_IMPORTED, null));
        return ImportResult.builder().imported(imported).skipped(skipped).build();
    }

    // --- helpers ---

    private static String stringField(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value != null && !(value instanceof String)) {
            throw new IllegalArgumentException(INVALID_FILE);
        }
        return (String) value;
    }

    private static LocalDateTime dateField(Map<?, ?> map, String key) {
        String value = stringField(map, key);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(INVALID_FILE);
        }
    }

    private static byte[] decodeBase64(String value, String field) {
        if (value == null) {
            throw new IllegalArgumentException("Invalid export file: " + field + " is missing");
        }
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid export file: " + field + " is not valid base64");
        }
    }

    private static boolean isBlank(char[] chars) {
        for (char ch : chars) {
            if (!Character.isWhitespace(ch)) return false;
        }
        return true;
    }

    private VaultUser loadUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + username));
    }

    private record ImportEntry(String purpose, String username, String password, String url, String notes,
                               List<String> tags, boolean note, boolean favourite,
                               LocalDateTime passwordChangedAt) {
        // Holds a password: keep it out of any log line.
        @Override
        public String toString() {
            return "ImportEntry[hidden]";
        }
    }

    private record Parsed(List<ImportEntry> entries, int skipped) {}

    /** ByteArrayOutputStream that can zero its backing array, so the plaintext JSON does not linger. */
    private static final class WipeableBuffer extends ByteArrayOutputStream {
        byte[] copy() {
            return Arrays.copyOf(buf, count);
        }

        void wipe() {
            Arrays.fill(buf, (byte) 0);
        }
    }
}
