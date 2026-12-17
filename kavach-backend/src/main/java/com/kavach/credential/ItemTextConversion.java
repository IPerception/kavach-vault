package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.domain.Credential;
import com.kavach.domain.CredentialPlain;
import com.kavach.domain.VaultUser;
import com.kavach.exception.VaultUpgradeException;
import com.kavach.repository.CredentialPlainRepository;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.VaultUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.SecretKey;
import javax.sql.DataSource;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Lock;

/**
 * One-time conversion of item text from the old plain columns (held in credential_plain by
 * migration 014) into encrypted blobs. It needs the master key, so it runs at unlock, from
 * AuthService.login after the password check and before the session starts.
 *
 * It is one transaction: for each held row it seals the text under the item's DEK, opens the
 * result again and compares it with the plain values, stores the blob and the title MAC, and
 * only then deletes the held copy. Any failure rolls the whole thing back, so a crash or an
 * error never loses text; the next unlock starts over. With nothing held it does nothing.
 *
 * A row that cannot be converted individually (its DEK does not open, or its title collides)
 * is left held and keeps listing with its plain text; it is retried at every unlock and is
 * removed with the item. Only ids are logged, never text.
 *
 * After the commit the database file still holds the old text in freed pages and in the
 * write-ahead log, so convertPending then scrubs: VACUUM rewrites the file (into the WAL), and
 * wal_checkpoint(TRUNCATE) moves that into the main file and empties the WAL. plaintext_scrubbed
 * records that this finished; until it is true every unlock tries again, so a scrub blocked by
 * another program reading the file only delays the cleanup. A failed scrub never fails the login.
 * When rows were pending, ItemTextConvertedEvent is published last (see BackupService).
 *
 * Lock order (see MasterKeyLock): the master-key READ lock is taken before the transaction
 * opens, never inside it; the connection pool has a single connection. The scrub runs after
 * both are gone: VACUUM cannot run inside a transaction, and the pool's one connection must be
 * free for it.
 */
@Component
public class ItemTextConversion {

    private static final Logger log = LoggerFactory.getLogger(ItemTextConversion.class);

    private final CredentialRepository credentialRepository;
    private final CredentialPlainRepository credentialPlainRepository;
    private final VaultUserRepository userRepository;
    private final EncryptionService encryptionService;
    private final ItemDetailsCipher itemDetailsCipher;
    private final MasterKeyLock masterKeyLock;
    private final TransactionTemplate transactionTemplate;
    private final DataSource dataSource;
    private final ApplicationEventPublisher eventPublisher;

    // Test hook: throw once this many rows have been converted, to prove the rollback. -1 = off.
    private volatile int failAfterRows = -1;

    public ItemTextConversion(CredentialRepository credentialRepository,
                              CredentialPlainRepository credentialPlainRepository,
                              VaultUserRepository userRepository,
                              EncryptionService encryptionService,
                              ItemDetailsCipher itemDetailsCipher,
                              MasterKeyLock masterKeyLock,
                              TransactionTemplate transactionTemplate,
                              DataSource dataSource,
                              ApplicationEventPublisher eventPublisher) {
        this.credentialRepository = credentialRepository;
        this.credentialPlainRepository = credentialPlainRepository;
        this.userRepository = userRepository;
        this.encryptionService = encryptionService;
        this.itemDetailsCipher = itemDetailsCipher;
        this.masterKeyLock = masterKeyLock;
        this.transactionTemplate = transactionTemplate;
        this.dataSource = dataSource;
        this.eventPublisher = eventPublisher;
    }

    void failAfterRows(int rows) {
        this.failAfterRows = rows;
    }

    /**
     * Encrypts every held row it can, scrubs the database file if it is not yet scrubbed, and
     * announces the conversion when there was anything held.
     *
     * @param masterKey the key just derived from the password (the session has not started)
     * @return how many rows were converted
     * @throws VaultUpgradeException when the transaction failed; nothing was changed
     */
    public int convertPending(Long userId, SecretKey masterKey) {
        boolean pending = credentialPlainRepository.count() > 0;
        int converted = pending ? convertLocked(userId, masterKey) : 0;
        // Also when nothing was held: an earlier scrub may have failed and left the flag false.
        scrubIfNeeded(userId);
        if (pending) {
            eventPublisher.publishEvent(new ItemTextConvertedEvent());
        }
        return converted;
    }

    private int convertLocked(Long userId, SecretKey masterKey) {
        Lock keyLock = masterKeyLock.readLock();
        keyLock.lock();
        try {
            Integer converted = transactionTemplate.execute(status -> convertRows(userId, masterKey));
            return converted == null ? 0 : converted;
        } catch (RuntimeException e) {
            // The cause can name a table or column, never a value, so it is safe to log.
            log.error("Encrypting the item text failed; the vault was left unchanged", e);
            throw new VaultUpgradeException(e);
        } finally {
            keyLock.unlock();
        }
    }

    /**
     * Rewrites the database file when plaintext_scrubbed is false, and sets it true only if the
     * rewrite completed. Never throws: the password was right, so the unlock goes on and the
     * next one retries.
     *
     * No lock and no transaction is held here, and this thread holds no connection (the
     * reads above returned theirs; open-in-view is off), so the pool's single connection is free.
     */
    private void scrubIfNeeded(Long userId) {
        try {
            if (userRepository.findById(userId).map(VaultUser::isPlaintextScrubbed).orElse(true)) {
                return;
            }
            if (!vacuumAndCheckpoint()) {
                log.warn("The database file could not be fully rewritten (another program may have it "
                        + "open); the cleanup of old item text will be retried at the next unlock");
                return;
            }
            transactionTemplate.executeWithoutResult(status ->
                    userRepository.findById(userId).ifPresent(user -> {
                        user.setPlaintextScrubbed(true);
                        userRepository.save(user);
                    }));
        } catch (SQLException | RuntimeException e) {
            log.warn("The database file could not be rewritten; the cleanup of old item text will be "
                    + "retried at the next unlock: {}", e.getMessage());
        }
    }

    /**
     * VACUUM writes the rewritten file into the WAL; only the checkpoint moves it into the main
     * file and empties the WAL, so both are needed (measured: VACUUM alone left the old text).
     * wal_checkpoint returns (busy, log, checkpointed); busy=1 means a reader stopped it.
     *
     * @return true when the checkpoint was not blocked
     */
    private boolean vacuumAndCheckpoint() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("VACUUM");
            try (ResultSet result = statement.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                return result.next() && result.getInt(1) == 0;
            }
        }
    }

    private int convertRows(Long userId, SecretKey masterKey) {
        VaultUser user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalStateException("Vault user not found"));

        byte[] titleKey = null;
        try {
            boolean hadTitleKey = user.getTitleKeyEncrypted() != null;
            titleKey = itemDetailsCipher.titleKey(user, masterKey);
            if (!hadTitleKey) {
                userRepository.save(user);
            }

            Map<Long, Credential> credentials = new HashMap<>();
            Set<ByteBuffer> macs = new HashSet<>();
            for (Credential credential : credentialRepository.findAllByUser(user)) {
                credentials.put(credential.getId(), credential);
                if (credential.getTitleMac() != null) {
                    macs.add(ByteBuffer.wrap(credential.getTitleMac()));
                }
            }

            List<CredentialPlain> held = credentialPlainRepository.findAll().stream()
                    .sorted(Comparator.comparing(CredentialPlain::getCredentialId))
                    .toList();
            int converted = 0;
            for (CredentialPlain plain : held) {
                if (failAfterRows >= 0 && converted >= failAfterRows) {
                    throw new IllegalStateException("Injected failure after " + converted + " rows");
                }
                Credential credential = credentials.get(plain.getCredentialId());
                if (credential != null && convertRow(plain, credential, masterKey, titleKey, macs)) {
                    converted++;
                }
            }

            if (converted > 0) {
                // The database file still has the old text in pages the migration freed.
                user.setPlaintextScrubbed(false);
                userRepository.save(user);
            }
            return converted;
        } finally {
            if (titleKey != null) Arrays.fill(titleKey, (byte) 0);
        }
    }

    /** @return true when the row was converted and its held copy deleted */
    private boolean convertRow(CredentialPlain plain, Credential credential, SecretKey masterKey,
                               byte[] titleKey, Set<ByteBuffer> macs) {
        byte[] dek = null;
        try {
            dek = encryptionService.decrypt(credential.getDekEncrypted(), masterKey);
            SecretKey dekKey = encryptionService.bytesToKey(dek);

            ItemDetails details = new ItemDetails(plain.getPurpose(), plain.getUsername(), plain.getUrl(),
                    plain.getNotes(), ItemDetails.parseTags(plain.getTags()));
            byte[] blob = itemDetailsCipher.seal(details, dekKey);
            // Prove the blob opens to exactly the text it replaces before the plain copy goes.
            if (!details.equals(itemDetailsCipher.open(blob, dekKey))) {
                throw new CryptoException("Item text did not survive a round trip");
            }
            byte[] mac = itemDetailsCipher.titleMac(titleKey, details.title());
            if (!macs.add(ByteBuffer.wrap(mac))) {
                throw new CryptoException("Title collides with another item");
            }

            credential.setDetailsEncrypted(blob);
            credential.setTitleMac(mac);
            credentialRepository.save(credential);
            credentialPlainRepository.delete(plain);
            return true;
        } catch (CryptoException | IllegalArgumentException e) {
            log.warn("Item {} could not be encrypted and keeps its text as it was; will retry at next unlock",
                    credential.getId());
            return false;
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }
}
