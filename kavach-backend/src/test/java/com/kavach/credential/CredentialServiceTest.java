package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.CredentialPlain;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real crypto, real mapper and a fake in-memory repository (which enforces the same
 * (user, title MAC) uniqueness as the database): what is stored is what the service wrote,
 * and what the list shows is what it decrypts.
 */
class CredentialServiceTest {

    private final EncryptionService crypto = new EncryptionService();
    private final ItemDetailsCipher cipher = new ItemDetailsCipher(crypto);

    private CredentialRepository credentialRepository;
    private CredentialPlainRepository plainRepository;
    private VaultUserRepository userRepository;
    private ApplicationEventPublisher eventPublisher;
    private HibpService hibpService;
    private SessionKeyStore sessionKeyStore;

    private CredentialService credentialService;
    private VaultUser testUser;
    private SecretKey masterKey;
    private final List<Credential> store = new ArrayList<>();
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        byte[] keyBytes = new byte[32];
        Arrays.fill(keyBytes, (byte) 7);
        masterKey = new SecretKeySpec(keyBytes, "AES");
        sessionKeyStore = new SessionKeyStore();
        sessionKeyStore.startSession(masterKey);

        testUser = VaultUser.builder()
                .id(1L).username("alice").email("alice@example.com")
                .masterPasswordHash("$2a$hashed").pbkdf2Salt(new byte[16])
                .createdAt(LocalDateTime.now()).build();

        userRepository = mock(VaultUserRepository.class);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        credentialRepository = mock(CredentialRepository.class);
        when(credentialRepository.save(any())).thenAnswer(inv -> {
            Credential c = inv.getArgument(0);
            boolean taken = c.getTitleMac() != null && store.stream().anyMatch(o -> o != c
                    && o.getUser().getId().equals(c.getUser().getId())
                    && Arrays.equals(o.getTitleMac(), c.getTitleMac()));
            if (taken) throw new DataIntegrityViolationException("UNIQUE constraint failed");
            if (c.getId() == null) c.setId(nextId++);
            if (!store.contains(c)) store.add(c);
            return c;
        });
        when(credentialRepository.findById(any())).thenAnswer(inv ->
                store.stream().filter(c -> c.getId().equals(inv.getArgument(0))).findFirst());
        when(credentialRepository.findAllByUser(any())).thenAnswer(inv -> List.copyOf(store));
        doAnswer(inv -> store.remove(inv.<Credential>getArgument(0))).when(credentialRepository)
                .delete(any(Credential.class));

        plainRepository = mock(CredentialPlainRepository.class);
        when(plainRepository.findById(any())).thenReturn(Optional.empty());
        eventPublisher = mock(ApplicationEventPublisher.class);
        hibpService = mock(HibpService.class);

        credentialService = new CredentialService(
                credentialRepository, plainRepository, cipher, userRepository, crypto,
                sessionKeyStore, Mappers.getMapper(CredentialMapper.class), eventPublisher, hibpService,
                new MasterKeyLock(), com.kavach.TestTransactions.noop());
    }

    // --- create ---

    @Test
    void create_success_storesOnlyEncryptedText() {
        CredentialSummaryDto result = credentialService.create(new CreateCredentialRequest(
                "Gmail", "alice@gmail.com", "secret", "https://mail.google.com", "work account",
                List.of("mail", "work")), "alice");

        assertThat(result.getPurpose()).isEqualTo("Gmail");
        assertThat(result.getUsername()).isEqualTo("alice@gmail.com");
        assertThat(result.getTags()).containsExactly("mail", "work");

        Credential stored = store.get(0);
        assertThat(stored.getCredentialType()).isEqualTo("PASSWORD");
        assertThat(stored.getDetailsEncrypted()).isNotNull();
        assertThat(stored.getTitleMac()).hasSize(32);
        assertThat(stored.getDekEncrypted()).isNotNull();
        for (String text : List.of("Gmail", "alice@gmail.com", "mail.google.com", "work account")) {
            assertThat(new String(stored.getDetailsEncrypted(), StandardCharsets.ISO_8859_1)).doesNotContain(text);
        }
        assertThat(openDetails(stored)).isEqualTo(new ItemDetails("Gmail", "alice@gmail.com",
                "https://mail.google.com", "work account", List.of("mail", "work")));
        assertThat(revealPassword(stored)).isEqualTo("secret");
    }

    @Test
    void create_keepsNullsAndCleansTags() {
        CredentialSummaryDto result = credentialService.create(new CreateCredentialRequest(
                "Gmail", null, "pw", null, null, List.of(" a ", "b,c", "")), "alice");

        // Same shape as before encryption: no username is "", url and notes stay null,
        // tags are trimmed and a comma still splits.
        assertThat(result.getUsername()).isEmpty();
        assertThat(result.getUrl()).isNull();
        assertThat(result.getNotes()).isNull();
        assertThat(result.getTags()).containsExactly("a", "b", "c");
        assertThat(credentialService.list("alice").get(0).getUrl()).isNull();
    }

    @Test
    void create_createsTheTitleKeyOnFirstUseAndReusesIt() {
        assertThat(testUser.getTitleKeyEncrypted()).isNull();

        credentialService.create(new CreateCredentialRequest("A", "u", "pw", "", "", null), "alice");
        byte[] wrapped = testUser.getTitleKeyEncrypted();
        assertThat(wrapped).isNotNull();
        verify(userRepository).save(testUser);

        credentialService.create(new CreateCredentialRequest("B", "u", "pw", "", "", null), "alice");
        assertThat(testUser.getTitleKeyEncrypted()).isSameAs(wrapped);
        // The MAC is HMAC-SHA256(title key, exact title).
        byte[] titleKey = crypto.decrypt(wrapped, masterKey);
        assertThat(store.get(0).getTitleMac()).isEqualTo(cipher.titleMac(titleKey, "A"));
        assertThat(store.get(1).getTitleMac()).isEqualTo(cipher.titleMac(titleKey, "B"));
    }

    @Test
    void create_duplicateTitle_throwsDuplicateCredentialException() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        assertThatThrownBy(() ->
                credentialService.create(new CreateCredentialRequest("Gmail", "bob", "pw2", "", "", null), "alice"))
                .isInstanceOf(DuplicateCredentialException.class);
        assertThat(store).hasSize(1);
    }

    @Test
    void create_sameTitleInAnotherCaseOrWithASpace_isAnotherItem() {
        for (String title : List.of("A", "a", "A ")) {
            credentialService.create(new CreateCredentialRequest(title, "u", "pw", "", "", null), "alice");
        }

        assertThat(store).hasSize(3);
        assertThat(credentialService.list("alice")).extracting(CredentialSummaryDto::getPurpose)
                .containsExactly("A", "a", "A ");
    }

    @Test
    void createNote_sharesTheTitleSpaceWithPasswords() {
        credentialService.create(new CreateCredentialRequest("Wifi", "u", "pw", "", "", null), "alice");

        assertThatThrownBy(() -> credentialService.createNote(new CreateNoteRequest("Wifi", "body", null), "alice"))
                .isInstanceOf(DuplicateCredentialException.class);

        credentialService.createNote(new CreateNoteRequest("Other", "body", List.of("home")), "alice");
        assertThatThrownBy(() ->
                credentialService.create(new CreateCredentialRequest("Other", "u", "pw", "", "", null), "alice"))
                .isInstanceOf(DuplicateCredentialException.class);
    }

    @Test
    void createNote_storesTheBodyAsTheSecretAndTheTitleAsText() {
        CredentialSummaryDto result = credentialService.createNote(
                new CreateNoteRequest("Wifi code", "the-body", List.of("home")), "alice");

        assertThat(result.getCredentialType()).isEqualTo("NOTE");
        assertThat(result.getPurpose()).isEqualTo("Wifi code");
        assertThat(result.getUsername()).isEmpty();
        Credential stored = store.get(0);
        assertThat(revealPassword(stored)).isEqualTo("the-body");
        assertThat(openDetails(stored).tags()).containsExactly("home");
    }

    @Test
    void create_publishesCreateAuditEvent() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        AuditEvent event = (AuditEvent) captor.getValue();
        assertThat(event.action()).isEqualTo(AuditAction.CREATE);
        assertThat(event.user()).isEqualTo(testUser);
    }

    @Test
    void create_setsPasswordChangedAt() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        assertThat(store.get(0).getPasswordChangedAt()).isNotNull();
    }

    @Test
    void createNote_setsPasswordChangedAt() {
        credentialService.createNote(new CreateNoteRequest("Note", "body", null), "alice");

        assertThat(store.get(0).getPasswordChangedAt()).isNotNull();
    }

    // --- list ---

    @Test
    void list_returnsAllCredentialsForUser() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");
        credentialService.create(new CreateCredentialRequest("GitHub", "alice2", "pw", "", "", null), "alice");

        List<CredentialSummaryDto> result = credentialService.list("alice");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getPurpose()).isEqualTo("Gmail");
        assertThat(result.get(0).getUsername()).isEqualTo("alice");
        assertThat(result.get(1).getPurpose()).isEqualTo("GitHub");
        assertThat(result.get(1).getUsername()).isEqualTo("alice2");
    }

    @Test
    void list_emptyVault_returnsEmptyList() {
        assertThat(credentialService.list("alice")).isEmpty();
    }

    @Test
    void list_blobThatDoesNotOpen_isListedAsUnreadableWithoutItsText() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "u", "n", List.of("t")), "alice");
        credentialService.create(new CreateCredentialRequest("GitHub", "bob", "pw", "", "", null), "alice");
        byte[] damaged = store.get(0).getDetailsEncrypted();
        damaged[damaged.length - 1] ^= 1;

        List<CredentialSummaryDto> result = credentialService.list("alice");

        assertThat(result.get(0).getPurpose()).isEqualTo("Unreadable item");
        assertThat(result.get(0).getUsername()).isNull();
        assertThat(result.get(0).getNotes()).isNull();
        assertThat(result.get(0).getTags()).isEmpty();
        // One damaged item does not hide the rest.
        assertThat(result.get(1).getPurpose()).isEqualTo("GitHub");
    }

    @Test
    void list_itemWhoseKeyDoesNotOpen_isListedAsUnreadable() {
        credentialService.create(new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");
        store.get(0).setDekEncrypted(new byte[60]);

        assertThat(credentialService.list("alice").get(0).getPurpose()).isEqualTo("Unreadable item");
    }

    @Test
    void list_itemStillHeldInThePlainTable_showsItsPlainText() {
        Credential held = Credential.builder().id(9L).user(testUser).credentialType("PASSWORD")
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
        store.add(held);
        when(plainRepository.findById(9L)).thenReturn(Optional.of(CredentialPlain.builder().credentialId(9L)
                .purpose("Old item").username("old-user").url("u").notes(null).tags("a, b").build()));

        CredentialSummaryDto dto = credentialService.list("alice").get(0);

        assertThat(dto.getPurpose()).isEqualTo("Old item");
        assertThat(dto.getUsername()).isEqualTo("old-user");
        assertThat(dto.getNotes()).isNull();
        assertThat(dto.getTags()).containsExactly("a", "b");
    }

    @Test
    void list_itemWithNeitherBlobNorHeldRow_isUnreadable() {
        store.add(Credential.builder().id(9L).user(testUser).credentialType("PASSWORD")
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());

        assertThat(credentialService.list("alice").get(0).getPurpose()).isEqualTo("Unreadable item");
    }

    // --- update ---

    @Test
    void update_withoutPassword_resealsTheTextUnderTheSameDek() {
        CredentialSummaryDto created = credentialService.create(new CreateCredentialRequest(
                "Gmail", "alice", "pw", "https://a", "n", List.of("x")), "alice");
        Credential stored = store.get(0);
        byte[] dekBefore = crypto.decrypt(stored.getDekEncrypted(), masterKey);

        CredentialSummaryDto result = credentialService.update(created.getId(),
                new UpdateCredentialRequest("newUser", null, "https://b", "m", List.of("y")), "alice");

        assertThat(result.getUsername()).isEqualTo("newUser");
        assertThat(crypto.decrypt(stored.getDekEncrypted(), masterKey)).isEqualTo(dekBefore);
        assertThat(revealPassword(stored)).isEqualTo("pw");
        // The title is part of the unique key and cannot be changed by an update.
        assertThat(credentialService.list("alice")).singleElement().satisfies(dto -> {
            assertThat(dto.getPurpose()).isEqualTo("Gmail");
            assertThat(dto.getUsername()).isEqualTo("newUser");
            assertThat(dto.getUrl()).isEqualTo("https://b");
            assertThat(dto.getNotes()).isEqualTo("m");
            assertThat(dto.getTags()).containsExactly("y");
        });
    }

    @Test
    void update_withNewPassword_usesANewDekAndTheTextStillOpensAfterwards() {
        CredentialSummaryDto created = credentialService.create(new CreateCredentialRequest(
                "Gmail", "alice", "oldPw", "https://a", "n", List.of("x")), "alice");
        Credential stored = store.get(0);
        byte[] dekBefore = crypto.decrypt(stored.getDekEncrypted(), masterKey);

        credentialService.update(created.getId(),
                new UpdateCredentialRequest("newUser", "newPw", "https://b", "m", List.of("y")), "alice");

        assertThat(crypto.decrypt(stored.getDekEncrypted(), masterKey)).isNotEqualTo(dekBefore);
        assertThat(revealPassword(stored)).isEqualTo("newPw");
        // The text has to be sealed under the NEW dek, or this list would show "Unreadable item".
        assertThat(credentialService.list("alice")).singleElement().satisfies(dto -> {
            assertThat(dto.getPurpose()).isEqualTo("Gmail");
            assertThat(dto.getUsername()).isEqualTo("newUser");
            assertThat(dto.getUrl()).isEqualTo("https://b");
            assertThat(dto.getNotes()).isEqualTo("m");
            assertThat(dto.getTags()).containsExactly("y");
        });
        assertThat(openDetails(stored).title()).isEqualTo("Gmail");
    }

    @Test
    void update_credentialNotFound_throwsCredentialNotFoundException() {
        assertThatThrownBy(() ->
                credentialService.update(99L, new UpdateCredentialRequest("u", "p", "", "", null), "alice"))
                .isInstanceOf(CredentialNotFoundException.class);
    }

    @Test
    void update_credentialBelongsToDifferentUser_throwsCredentialNotFoundException() {
        store.add(otherUsersCredential());

        assertThatThrownBy(() ->
                credentialService.update(1L, new UpdateCredentialRequest("u", "p", "", "", null), "alice"))
                .isInstanceOf(CredentialNotFoundException.class);
    }

    @Test
    void update_itemThatIsStillHeldPlain_isRefused() {
        store.add(Credential.builder().id(9L).user(testUser).credentialType("PASSWORD")
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());

        assertThatThrownBy(() ->
                credentialService.update(9L, new UpdateCredentialRequest("u", "p", "", "", null), "alice"))
                .isInstanceOf(CryptoException.class);
    }

    @Test
    void update_publishesUpdateAuditEvent() {
        CredentialSummaryDto created = credentialService.create(
                new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        credentialService.update(created.getId(), new UpdateCredentialRequest("alice", "newPw", "", "", null), "alice");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        AuditEvent event = (AuditEvent) captor.getAllValues().get(1);
        assertThat(event.action()).isEqualTo(AuditAction.UPDATE);
    }

    @Test
    void update_differentPassword_setsPasswordChangedAt() {
        LocalDateTime longAgo = LocalDateTime.now().minusDays(120);
        Credential stored = createAged("Gmail", "oldPw", longAgo);

        credentialService.update(stored.getId(), new UpdateCredentialRequest("alice", "newPw", "", "", null), "alice");

        assertThat(stored.getPasswordChangedAt()).isAfter(longAgo);
    }

    @Test
    void update_samePassword_leavesPasswordChangedAt() {
        LocalDateTime longAgo = LocalDateTime.now().minusDays(120);
        Credential stored = createAged("Gmail", "samePw", longAgo);
        byte[] dekBefore = crypto.decrypt(stored.getDekEncrypted(), masterKey);

        credentialService.update(stored.getId(), new UpdateCredentialRequest("alice", "samePw", "", "", null), "alice");

        assertThat(stored.getPasswordChangedAt()).isEqualTo(longAgo);
        // Still re-encrypted under a fresh DEK, as before.
        assertThat(crypto.decrypt(stored.getDekEncrypted(), masterKey)).isNotEqualTo(dekBefore);
        assertThat(credentialService.list("alice").get(0).getPurpose()).isEqualTo("Gmail");
    }

    @Test
    void update_blankPassword_leavesPasswordChangedAt() {
        LocalDateTime longAgo = LocalDateTime.now().minusDays(120);
        Credential stored = createAged("Gmail", "pw", longAgo);
        byte[] encryptedBefore = stored.getEncryptedPassword();

        credentialService.update(stored.getId(), new UpdateCredentialRequest("alice", "", "", "", null), "alice");

        assertThat(stored.getPasswordChangedAt()).isEqualTo(longAgo);
        assertThat(stored.getEncryptedPassword()).isSameAs(encryptedBefore);
    }

    @Test
    void update_metadataOnly_leavesPasswordChangedAtButBumpsUpdatedAt() {
        LocalDateTime longAgo = LocalDateTime.now().minusDays(120);
        Credential stored = createAged("Gmail", "pw", longAgo);
        stored.setUpdatedAt(longAgo);

        credentialService.update(stored.getId(),
                new UpdateCredentialRequest("newUser", null, "https://x.test", "", null), "alice");

        assertThat(stored.getPasswordChangedAt()).isEqualTo(longAgo);
        assertThat(stored.getUpdatedAt()).isAfter(longAgo);
    }

    // --- toggleFavourite ---

    @Test
    void toggleFavourite_flipsFlagWithoutTouchingUpdatedAt_andReturnsTheText() {
        LocalDateTime longAgo = LocalDateTime.now().minusDays(120);
        Credential stored = createAged("Gmail", "pw", longAgo);
        stored.setUpdatedAt(longAgo);

        CredentialSummaryDto dto = credentialService.toggleFavourite(stored.getId(), "alice");

        // Starring an old password must not hide it from the password-age warnings.
        assertThat(stored.isFavourite()).isTrue();
        assertThat(stored.getUpdatedAt()).isEqualTo(longAgo);
        assertThat(dto.isFavourite()).isTrue();
        assertThat(dto.getPurpose()).isEqualTo("Gmail");
        assertThat(dto.getUsername()).isEqualTo("alice");

        assertThat(credentialService.toggleFavourite(stored.getId(), "alice").isFavourite()).isFalse();
    }

    // --- delete ---

    @Test
    void delete_success_deletesFromRepository() {
        CredentialSummaryDto created = credentialService.create(
                new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        credentialService.delete(created.getId(), "alice");

        assertThat(store).isEmpty();
    }

    @Test
    void delete_credentialNotFound_throwsCredentialNotFoundException() {
        assertThatThrownBy(() -> credentialService.delete(99L, "alice"))
                .isInstanceOf(CredentialNotFoundException.class);
    }

    @Test
    void delete_credentialBelongsToDifferentUser_throwsCredentialNotFoundException() {
        store.add(otherUsersCredential());

        assertThatThrownBy(() -> credentialService.delete(1L, "alice"))
                .isInstanceOf(CredentialNotFoundException.class);
        assertThat(store).hasSize(1);
    }

    @Test
    void delete_publishesDeleteAuditEvent() {
        CredentialSummaryDto created = credentialService.create(
                new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), "alice");

        credentialService.delete(created.getId(), "alice");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        assertThat(((AuditEvent) captor.getAllValues().get(1)).action()).isEqualTo(AuditAction.DELETE);
    }

    // --- createImported ---

    @Test
    void createImported_keepsFavouriteAndPasswordAge() {
        LocalDateTime changed = LocalDateTime.now().minusYears(2);

        credentialService.createImported(
                new CreateCredentialRequest("Gmail", "alice", "pw", "", "", null), true, changed, "alice");

        assertThat(store.get(0).isFavourite()).isTrue();
        assertThat(store.get(0).getPasswordChangedAt()).isEqualTo(changed);
    }

    @Test
    void createImported_missingOrFutureDate_meansNow() {
        credentialService.createImported(
                new CreateCredentialRequest("A", "u", "pw", "", "", null), false, null, "alice");
        credentialService.createImported(
                new CreateCredentialRequest("B", "u", "pw", "", "", null), false,
                LocalDateTime.now().plusYears(5), "alice");

        LocalDateTime limit = LocalDateTime.now().plusMinutes(1);
        assertThat(store).allSatisfy(c ->
                assertThat(c.getPasswordChangedAt()).isNotNull().isBefore(limit));
    }

    @Test
    void createImportedNote_keepsFavouriteAndPasswordAge() {
        LocalDateTime changed = LocalDateTime.now().minusDays(40);

        credentialService.createImportedNote(new CreateNoteRequest("Wifi", "body", null), true, changed, "alice");

        assertThat(store.get(0).getCredentialType()).isEqualTo("NOTE");
        assertThat(store.get(0).isFavourite()).isTrue();
        assertThat(store.get(0).getPasswordChangedAt()).isEqualTo(changed);
    }

    // --- healthReport ---

    @Test
    void healthReport_emptyVault_returnsEmptyList() {
        assertThat(credentialService.healthReport("alice")).isEmpty();
    }

    @Test
    void healthReport_weakPassword_scoreIsZeroAndLabelIsVeryWeak() {
        credentialService.create(new CreateCredentialRequest("Gmail", "u", "abc", "", "", null), "alice");

        var report = credentialService.healthReport("alice");

        assertThat(report).hasSize(1);
        assertThat(report.get(0).getPurpose()).isEqualTo("Gmail");
        assertThat(report.get(0).getStrengthScore()).isZero();
        assertThat(report.get(0).getStrengthLabel()).isEqualTo("Very Weak");
    }

    @Test
    void healthReport_strongPassword_scoreIsFourAndLabelIsVeryStrong() {
        credentialService.create(new CreateCredentialRequest("GitHub", "u", "Str0ng!Pass#1", "", "", null), "alice");

        var report = credentialService.healthReport("alice");

        assertThat(report.get(0).getStrengthScore()).isEqualTo(4);
        assertThat(report.get(0).getStrengthLabel()).isEqualTo("Very Strong");
    }

    @Test
    void healthReport_duplicatePasswords_bothFlaggedAsDuplicate() {
        credentialService.create(new CreateCredentialRequest("Gmail", "u", "shared123", "", "", null), "alice");
        credentialService.create(new CreateCredentialRequest("GitHub", "u", "shared123", "", "", null), "alice");

        var report = credentialService.healthReport("alice");

        assertThat(report).hasSize(2);
        assertThat(report).allMatch(CredentialHealthDto::isDuplicate);
        assertThat(report).extracting(CredentialHealthDto::getPurpose).containsExactly("Gmail", "GitHub");
    }

    @Test
    void healthReport_distinctPasswords_neitherFlaggedAsDuplicate() {
        credentialService.create(new CreateCredentialRequest("Gmail", "u", "passwordA", "", "", null), "alice");
        credentialService.create(new CreateCredentialRequest("GitHub", "u", "passwordB", "", "", null), "alice");

        assertThat(credentialService.healthReport("alice")).noneMatch(CredentialHealthDto::isDuplicate);
    }

    @Test
    void healthReport_leavesNotesOut() {
        credentialService.create(new CreateCredentialRequest("Gmail", "u", "pw", "", "", null), "alice");
        credentialService.createNote(new CreateNoteRequest("Wifi", "body", null), "alice");

        assertThat(credentialService.healthReport("alice")).extracting(CredentialHealthDto::getPurpose)
                .containsExactly("Gmail");
    }

    @Test
    void healthReport_includesUpdatedAtAndPasswordChangedAt() {
        LocalDateTime changed = LocalDateTime.of(2024, 3, 1, 9, 0);
        LocalDateTime updated = LocalDateTime.of(2025, 1, 1, 12, 0);
        Credential stored = createAged("Gmail", "pw", changed);
        stored.setUpdatedAt(updated);

        var report = credentialService.healthReport("alice");

        assertThat(report.get(0).getPasswordChangedAt()).isEqualTo(changed);
        assertThat(report.get(0).getUpdatedAt()).isEqualTo(updated);
    }

    // --- checkBreaches ---

    @Test
    void checkBreaches_namesEachItemByItsDecryptedTitle() {
        credentialService.create(new CreateCredentialRequest("Gmail", "u", "pw", "", "", null), "alice");
        when(hibpService.countBreaches(any())).thenReturn(3);

        List<BreachCheckResult> results = credentialService.checkBreaches("alice");

        assertThat(results).singleElement().satisfies(r -> {
            assertThat(r.getPurpose()).isEqualTo("Gmail");
            assertThat(r.isBreached()).isTrue();
            assertThat(r.getCount()).isEqualTo(3);
        });
    }

    // --- helpers ---

    private Credential createAged(String title, String password, LocalDateTime passwordChangedAt) {
        credentialService.create(new CreateCredentialRequest(title, "alice", password, "", "", null), "alice");
        Credential stored = store.get(store.size() - 1);
        stored.setPasswordChangedAt(passwordChangedAt);
        return stored;
    }

    private Credential otherUsersCredential() {
        VaultUser otherUser = VaultUser.builder().id(2L).username("bob")
                .masterPasswordHash("h").pbkdf2Salt(new byte[16])
                .email("bob@example.com").createdAt(LocalDateTime.now()).build();
        return Credential.builder()
                .id(1L).user(otherUser)
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
    }

    private ItemDetails openDetails(Credential c) {
        byte[] dek = crypto.decrypt(c.getDekEncrypted(), masterKey);
        return cipher.open(c.getDetailsEncrypted(), crypto.bytesToKey(dek));
    }

    private String revealPassword(Credential c) {
        byte[] dek = crypto.decrypt(c.getDekEncrypted(), masterKey);
        return new String(crypto.decrypt(c.getEncryptedPassword(), crypto.bytesToKey(dek)), StandardCharsets.UTF_8);
    }
}
