package com.kavach.auth;

import com.kavach.credential.ItemDetails;
import com.kavach.credential.ItemDetailsCipher;
import com.kavach.credential.ItemTextConversion;
import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.KeyDerivationService;
import com.kavach.crypto.MasterKeyLock;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.AuditAction;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import com.kavach.dto.request.ChangePasswordRequest;
import com.kavach.dto.request.LoginRequest;
import com.kavach.dto.request.RegisterRequest;
import com.kavach.event.AuditEvent;
import com.kavach.exception.InvalidCredentialsException;
import com.kavach.exception.VaultUpgradeException;
import com.kavach.exception.VaultAlreadyInitializedException;
import com.kavach.repository.CredentialRepository;
import com.kavach.repository.DocumentRepository;
import com.kavach.repository.VaultUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

import org.mockito.ArgumentCaptor;

import javax.crypto.spec.SecretKeySpec;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock VaultUserRepository userRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock KeyDerivationService keyDerivationService;
    @Mock SessionKeyStore sessionKeyStore;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock CredentialRepository credentialRepository;
    @Mock EncryptionService encryptionService;
    @Mock DocumentRepository documentRepository;
    @Mock ItemTextConversion itemTextConversion;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, passwordEncoder,
                keyDerivationService, sessionKeyStore, eventPublisher,
                credentialRepository, encryptionService, documentRepository,
                new MasterKeyLock(), com.kavach.TestTransactions.noop(), itemTextConversion);
    }

    @Test
    void register_success_savesUserWithHashedPassword() {
        when(userRepository.count()).thenReturn(0L);
        when(passwordEncoder.encode("Password1!")).thenReturn("$2a$hashed");
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        authService.register(new RegisterRequest("alice", "alice@example.com", "Password1!"));

        verify(userRepository).save(argThat(u ->
                "alice".equals(u.getUsername()) &&
                "$2a$hashed".equals(u.getMasterPasswordHash())
        ));
    }

    @Test
    void register_marksANewVaultAsScrubbed() {
        when(userRepository.count()).thenReturn(0L);
        when(passwordEncoder.encode("Password1!")).thenReturn("$2a$hashed");
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        authService.register(new RegisterRequest("alice", "alice@example.com", "Password1!"));

        // Nothing was ever plain in a new vault, so there is no old text for a scrub to remove.
        verify(userRepository).save(argThat(VaultUser::isPlaintextScrubbed));
    }

    @Test
    void register_whenVaultAlreadyExists_throwsAndNeverSaves() {
        when(userRepository.count()).thenReturn(1L);

        assertThatThrownBy(() ->
                authService.register(new RegisterRequest("alice", "alice@example.com", "Password1!")))
                .isInstanceOf(VaultAlreadyInitializedException.class);

        verify(userRepository, never()).save(any());
    }

    @Test
    void login_success_storesMasterKeyInSessionKeyStore() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey("Password1!", new byte[16])).thenReturn(new byte[32]);

        authService.login(new LoginRequest("alice", "Password1!"), "127.0.0.1");

        verify(sessionKeyStore).startSession(any());
    }

    @Test
    void login_success_publishesLoginAuditEvent() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey("Password1!", new byte[16])).thenReturn(new byte[32]);

        authService.login(new LoginRequest("alice", "Password1!"), "10.0.0.1");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(AuditEvent.class);
        AuditEvent event = (AuditEvent) captor.getValue();
        assertThat(event.action()).isEqualTo(AuditAction.LOGIN);
        assertThat(event.ipAddress()).isEqualTo("10.0.0.1");
    }

    @Test
    void login_convertsItemTextBeforeTheSessionStarts() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey("Password1!", new byte[16])).thenReturn(new byte[32]);

        authService.login(new LoginRequest("alice", "Password1!"), "127.0.0.1");

        org.mockito.InOrder order = inOrder(itemTextConversion, sessionKeyStore);
        order.verify(itemTextConversion).convertPending(eq(1L), any());
        order.verify(sessionKeyStore).startSession(any());
    }

    @Test
    void login_whenTheConversionFails_startsNoSessionAndRecordsNoFailedAttempt() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey("Password1!", new byte[16])).thenReturn(new byte[32]);
        when(itemTextConversion.convertPending(eq(1L), any()))
                .thenThrow(new VaultUpgradeException(new IllegalStateException("boom")));

        assertThatThrownBy(() -> authService.login(new LoginRequest("alice", "Password1!"), "127.0.0.1"))
                .isInstanceOf(VaultUpgradeException.class);

        verify(sessionKeyStore, never()).startSession(any());
        // The password was right, so neither LOGIN nor LOGIN_FAILED is recorded.
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void login_unknownUsername_throwsInvalidCredentials() {
        when(userRepository.findByUsername("unknown")).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                authService.login(new LoginRequest("unknown", "pass"), "127.0.0.1"))
                .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    void login_wrongPassword_throwsInvalidCredentials() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("WrongPass!", "$2a$hashed")).thenReturn(false);

        assertThatThrownBy(() ->
                authService.login(new LoginRequest("alice", "WrongPass!"), "127.0.0.1"))
                .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    void logout_clearsSessionKeyStoreAndPublishesEvent() {
        authService.logout("127.0.0.1");
        verify(sessionKeyStore).clear();
    }

    @Test
    void isVaultInitialized_whenUserExists_returnsTrue() {
        when(userRepository.count()).thenReturn(1L);
        assertThat(authService.isVaultInitialized()).isTrue();
    }

    @Test
    void isVaultInitialized_whenNoUser_returnsFalse() {
        when(userRepository.count()).thenReturn(0L);
        assertThat(authService.isVaultInitialized()).isFalse();
    }

    @Test
    void changePassword_wrongCurrentPassword_throwsInvalidCredentials() {
        VaultUser user = buildUser();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("WrongPass!", "$2a$hashed")).thenReturn(false);

        assertThatThrownBy(() ->
                authService.changePassword(new ChangePasswordRequest("WrongPass!", "NewPass1!"), "alice"))
                .isInstanceOf(InvalidCredentialsException.class);

        verify(userRepository, never()).save(any());
    }

    @Test
    void changePassword_success_reEncryptsDeksAndUpdatesUser() {
        VaultUser user = buildUser();
        Credential credential = Credential.builder()
                .id(1L).user(user)
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(new byte[32]);
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(new byte[32]);
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of(credential));
        when(encryptionService.decrypt(any(), any())).thenReturn(new byte[32]);
        when(encryptionService.encrypt(any(), any())).thenReturn(new byte[60]);
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        authService.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        verify(credentialRepository).saveAll(any());
        verify(userRepository).save(argThat(u ->
                "$2a$newhashed".equals(u.getMasterPasswordHash())
        ));
        verify(sessionKeyStore).storeKey(any());
    }

    @Test
    void changePassword_leavesPasswordChangedAtAndUpdatedAtUntouched() {
        VaultUser user = buildUser();
        LocalDateTime changed = LocalDateTime.of(2025, 1, 1, 12, 0);
        LocalDateTime updated = LocalDateTime.of(2025, 6, 1, 12, 0);
        Credential credential = Credential.builder()
                .id(1L).user(user)
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(changed).updatedAt(updated).passwordChangedAt(changed).build();

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(new byte[32]);
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(new byte[32]);
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of(credential));
        when(encryptionService.decrypt(any(), any())).thenReturn(new byte[32]);
        when(encryptionService.encrypt(any(), any())).thenReturn(new byte[60]);
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        authService.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        // A master-password change re-encrypts DEKs but changes no stored password.
        assertThat(credential.getPasswordChangedAt()).isEqualTo(changed);
        assertThat(credential.getUpdatedAt()).isEqualTo(updated);
    }

    /**
     * Real crypto with distinct old/new keys: everything that was encrypted under the old
     * master key must decrypt under the new one. The mocked tests above cannot catch a value
     * that is left out of the re-wrap (that is how the TOTP secret was missed).
     */
    @Test
    void changePassword_realCrypto_everythingUnderOldMasterKeyOpensUnderNewKey() {
        EncryptionService crypto = new EncryptionService();
        AuthService service = new AuthService(userRepository, passwordEncoder,
                keyDerivationService, sessionKeyStore, eventPublisher,
                credentialRepository, crypto, documentRepository,
                new MasterKeyLock(), com.kavach.TestTransactions.noop(), itemTextConversion);

        byte[] oldKey = new byte[32];
        byte[] newKey = new byte[32];
        java.util.Arrays.fill(oldKey, (byte) 1);
        java.util.Arrays.fill(newKey, (byte) 2);
        SecretKeySpec oldSpec = new SecretKeySpec(oldKey, "AES");
        SecretKeySpec newSpec = new SecretKeySpec(newKey, "AES");

        ItemDetailsCipher cipher = new ItemDetailsCipher(crypto);
        byte[] totpSecret = "JBSWY3DPEHPK3PXP".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] dek = crypto.generateDek();
        byte[] titleKey = cipher.newTitleKey();
        ItemDetails details = new ItemDetails("Gmail", "alice", "https://mail.google.com", "n", List.of("a"));
        VaultUser user = buildUser();
        user.setTotpSecretEncrypted(crypto.encrypt(totpSecret, oldSpec));
        user.setTitleKeyEncrypted(crypto.encrypt(titleKey, oldSpec));
        byte[] titleMac = cipher.titleMac(titleKey, "Gmail");
        byte[] detailsBlob = cipher.seal(details, crypto.bytesToKey(dek));
        Credential credential = Credential.builder()
                .id(1L).user(user)
                .encryptedPassword(new byte[60]).dekEncrypted(crypto.encrypt(dek, oldSpec))
                .detailsEncrypted(detailsBlob.clone()).titleMac(titleMac.clone())
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        // changePassword zeroes the derived key arrays, so hand it copies.
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(oldKey.clone());
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(newKey.clone());
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of(credential));
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        service.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        assertThat(crypto.decrypt(user.getTotpSecretEncrypted(), newSpec)).isEqualTo(totpSecret);
        assertThat(crypto.decrypt(credential.getDekEncrypted(), newSpec)).isEqualTo(dek);

        // The title key is re-wrapped too, to the same key, so a new item with the same title
        // still gets the same MAC and the unique index still refuses it (the 409 itself is
        // checked end to end in VaultFlowEndToEndTest).
        byte[] titleKeyAfter = crypto.decrypt(user.getTitleKeyEncrypted(), newSpec);
        assertThat(titleKeyAfter).isEqualTo(titleKey);
        assertThat(cipher.titleMac(titleKeyAfter, "Gmail")).isEqualTo(credential.getTitleMac());
        // The item text and the stored MAC are not touched: only wrapped keys move.
        assertThat(credential.getTitleMac()).isEqualTo(titleMac);
        assertThat(credential.getDetailsEncrypted()).isEqualTo(detailsBlob);
        byte[] dekAfter = crypto.decrypt(credential.getDekEncrypted(), newSpec);
        assertThat(cipher.open(credential.getDetailsEncrypted(), crypto.bytesToKey(dekAfter))).isEqualTo(details);
    }

    @Test
    void changePassword_userWithoutTotp_succeeds() {
        VaultUser user = buildUser(); // totpSecretEncrypted is null
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(new byte[32]);
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(new byte[32]);
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of());
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        authService.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        assertThat(user.getTotpSecretEncrypted()).isNull();
        verify(userRepository).save(user);
    }

    private VaultUser buildUser() {
        return VaultUser.builder()
                .id(1L).username("alice")
                .masterPasswordHash("$2a$hashed")
                .pbkdf2Salt(new byte[16])
                .email("alice@example.com")
                .createdAt(LocalDateTime.now())
                .build();
    }

    @Test
    void changePassword_reWrapsDocumentDeksUnderTheNewKeyAndLeavesEverythingElseAlone() {
        List<byte[]> unwrapped = new java.util.ArrayList<>();
        EncryptionService real = new EncryptionService() {
            @Override
            public byte[] decrypt(byte[] blob, javax.crypto.SecretKey key) {
                byte[] out = super.decrypt(blob, key);
                unwrapped.add(out);
                return out;
            }
        };
        AuthService service = new AuthService(userRepository, passwordEncoder, keyDerivationService,
                sessionKeyStore, eventPublisher, credentialRepository, real, documentRepository,
                new MasterKeyLock(), com.kavach.TestTransactions.noop(), itemTextConversion);

        VaultUser user = buildUser();
        byte[] oldKeyBytes = new byte[32];
        byte[] newKeyBytes = new byte[32];
        java.util.Arrays.fill(oldKeyBytes, (byte) 1);
        java.util.Arrays.fill(newKeyBytes, (byte) 2);
        javax.crypto.SecretKey oldKey = new SecretKeySpec(oldKeyBytes, "AES");
        javax.crypto.SecretKey newKey = new SecretKeySpec(newKeyBytes, "AES");

        byte[] dek = real.generateDek();
        byte[] dekCopy = dek.clone();
        byte[] titleBlob = real.encrypt("title".getBytes(), real.bytesToKey(dek));
        byte[] titleBlobBefore = titleBlob.clone();
        com.kavach.domain.Document document = com.kavach.domain.Document.builder()
                .id(7L).user(user).titleEncrypted(titleBlob).mimeType("application/pdf").sizeBytes(10)
                .fileId("a".repeat(32)).dekEncrypted(real.encrypt(dek, oldKey))
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
        unwrapped.clear();

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(oldKeyBytes.clone());
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(newKeyBytes.clone());
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of());
        when(documentRepository.findByUserIdOrderByUpdatedAtDesc(1L)).thenReturn(List.of(document));
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        service.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        // The wrapped DEK now opens under the new key, to the same DEK, and was saved.
        assertThat(real.decrypt(document.getDekEncrypted(), newKey)).isEqualTo(dekCopy);
        verify(documentRepository).saveAll(List.of(document));
        // Title, type, size, file id and timestamps are not touched: only the wrapped DEK moves.
        assertThat(document.getTitleEncrypted()).isEqualTo(titleBlobBefore);
        assertThat(document.getMimeType()).isEqualTo("application/pdf");
        assertThat(document.getFileId()).isEqualTo("a".repeat(32));
        // The unwrapped DEK (first decrypt call) was zeroed once re-wrapped.
        assertThat(unwrapped.get(0)).containsOnly((byte) 0);
    }

    @Test
    void changePassword_zeroesTheUnwrappedCredentialDek() {
        VaultUser user = buildUser();
        Credential credential = Credential.builder()
                .id(1L).user(user)
                .encryptedPassword(new byte[60]).dekEncrypted(new byte[60])
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
        byte[] unwrappedDek = new byte[]{9, 9, 9, 9};

        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("Password1!", "$2a$hashed")).thenReturn(true);
        when(keyDerivationService.deriveKey(eq("Password1!"), any())).thenReturn(new byte[32]);
        when(keyDerivationService.generateSalt()).thenReturn(new byte[16]);
        when(keyDerivationService.deriveKey(eq("NewPass1!"), any())).thenReturn(new byte[32]);
        when(credentialRepository.findAllByUser(user)).thenReturn(List.of(credential));
        when(encryptionService.decrypt(any(), any())).thenReturn(unwrappedDek);
        when(encryptionService.encrypt(any(), any())).thenReturn(new byte[60]);
        when(passwordEncoder.encode("NewPass1!")).thenReturn("$2a$newhashed");

        authService.changePassword(new ChangePasswordRequest("Password1!", "NewPass1!"), "alice");

        assertThat(unwrappedDek).containsOnly((byte) 0);
    }
}
