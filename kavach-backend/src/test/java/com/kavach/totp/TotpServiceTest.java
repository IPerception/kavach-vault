package com.kavach.totp;

import com.kavach.crypto.EncryptionService;
import com.kavach.crypto.SessionKeyStore;
import com.kavach.domain.VaultUser;
import com.kavach.dto.TotpSetupResponse;
import com.kavach.exception.CodeAlreadyUsedException;
import com.kavach.exception.InvalidOtpException;
import com.kavach.exception.TooManyCodeAttemptsException;
import com.kavach.repository.VaultUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Optional;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TotpServiceTest {

    @Mock TotpProvider totpProvider;
    @Mock VaultUserRepository userRepository;
    @Mock EncryptionService encryptionService;
    @Mock SessionKeyStore sessionKeyStore;

    private final MutableClock clock = new MutableClock();
    private TotpService totpService;
    private VaultUser testUser;
    private final SecretKey masterKey = new SecretKeySpec(new byte[32], "AES");

    @BeforeEach
    void setUp() {
        totpService = new TotpService(totpProvider, userRepository, encryptionService, sessionKeyStore, new com.kavach.crypto.MasterKeyLock(), clock);
        testUser = VaultUser.builder()
                .id(1L).username("alice").email("alice@example.com")
                .masterPasswordHash("$2a$hashed").pbkdf2Salt(new byte[16])
                .createdAt(LocalDateTime.now()).build();
    }

    @Test
    void initiateSetup_generatesSecretAndReturnsQrInfo() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri("TESTSECRET", "alice@example.com", "Kavach"))
                .thenReturn("otpauth://totp/Kavach:alice@example.com?secret=TESTSECRET&issuer=Kavach");

        TotpSetupResponse response = totpService.initiateSetup("alice");

        assertThat(response.secret()).isEqualTo("TESTSECRET");
        assertThat(response.qrCodeUri()).contains("TESTSECRET");
    }

    @Test
    void confirmSetup_validCode_encryptsAndStoresSecret() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri(any(), any(), any())).thenReturn("otpauth://...");
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "123456")).thenReturn(OptionalLong.of(100));
        when(sessionKeyStore.getKey()).thenReturn(masterKey);
        when(encryptionService.encrypt(any(), eq(masterKey))).thenReturn(new byte[]{1, 2, 3});

        totpService.initiateSetup("alice");
        totpService.confirmSetup("123456", "alice");

        assertThat(testUser.getTotpSecretEncrypted()).isEqualTo(new byte[]{1, 2, 3});
        verify(userRepository).save(testUser);
    }

    @Test
    void confirmSetup_waitsWhileAPasswordChangeHoldsTheMasterKeyLock() throws Exception {
        com.kavach.crypto.MasterKeyLock lock = new com.kavach.crypto.MasterKeyLock();
        TotpService service = new TotpService(totpProvider, userRepository, encryptionService,
                sessionKeyStore, lock, clock);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri(any(), any(), any())).thenReturn("otpauth://...");
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "123456")).thenReturn(OptionalLong.of(100));
        when(sessionKeyStore.getKey()).thenReturn(masterKey);
        when(encryptionService.encrypt(any(), eq(masterKey))).thenReturn(new byte[]{1, 2, 3});
        service.initiateSetup("alice");

        lock.writeLock().lock(); // a master password change in progress
        Thread confirm = new Thread(() -> service.confirmSetup("123456", "alice"));
        try {
            confirm.start();
            confirm.join(300);
            assertThat(confirm.isAlive()).isTrue();
            verify(userRepository, never()).save(any());
        } finally {
            lock.writeLock().unlock();
        }
        confirm.join(5000);
        assertThat(confirm.isAlive()).isFalse();
        verify(userRepository).save(testUser);
    }

    @Test
    void confirmSetup_noPendingSetup_throwsInvalidOtpException() {
        assertThatThrownBy(() -> totpService.confirmSetup("123456", "alice"))
                .isInstanceOf(InvalidOtpException.class);
    }

    @Test
    void confirmSetup_wrongCode_throwsInvalidOtpException() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri(any(), any(), any())).thenReturn("otpauth://...");
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "000000")).thenReturn(OptionalLong.empty());

        totpService.initiateSetup("alice");

        assertThatThrownBy(() -> totpService.confirmSetup("000000", "alice"))
                .isInstanceOf(InvalidOtpException.class);
    }

    @Test
    void confirmSetup_wrongCode_doesNotClearPendingSecret() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri(any(), any(), any())).thenReturn("otpauth://...");
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "000000")).thenReturn(OptionalLong.empty());
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "123456")).thenReturn(OptionalLong.of(100));
        when(sessionKeyStore.getKey()).thenReturn(masterKey);
        when(encryptionService.encrypt(any(), any())).thenReturn(new byte[]{1});

        totpService.initiateSetup("alice");
        assertThatThrownBy(() -> totpService.confirmSetup("000000", "alice"))
                .isInstanceOf(InvalidOtpException.class);

        // Second attempt with correct code should still work (pending secret not cleared)
        totpService.confirmSetup("123456", "alice");
        verify(userRepository).save(testUser);
    }

    @Test
    void isValidCode_validCode_returnsTrue() {
        byte[] encryptedSecret = new byte[]{1, 2, 3};
        testUser.setTotpSecretEncrypted(encryptedSecret);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(sessionKeyStore.getKey()).thenReturn(masterKey);
        when(encryptionService.decrypt(eq(encryptedSecret), eq(masterKey)))
                .thenReturn("TESTSECRET".getBytes());
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "123456")).thenReturn(OptionalLong.of(100));

        assertThat(totpService.isValidCode("123456", "alice")).isTrue();
    }

    @Test
    void isValidCode_invalidCode_returnsFalse() {
        byte[] encryptedSecret = new byte[]{1, 2, 3};
        testUser.setTotpSecretEncrypted(encryptedSecret);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        when(sessionKeyStore.getKey()).thenReturn(masterKey);
        when(encryptionService.decrypt(eq(encryptedSecret), eq(masterKey)))
                .thenReturn("TESTSECRET".getBytes());
        when(totpProvider.findMatchingTimeStep("TESTSECRET", "000000")).thenReturn(OptionalLong.empty());

        assertThat(totpService.isValidCode("000000", "alice")).isFalse();
    }

    @Test
    void isValidCode_totpNotSetUp_returnsFalse() {
        testUser.setTotpSecretEncrypted(null);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));

        assertThat(totpService.isValidCode("123456", "alice")).isFalse();
        verifyNoInteractions(encryptionService, totpProvider);
    }

    // ---- failed-code limit and single use ----

    private void stubStoredSecret() {
        byte[] encryptedSecret = new byte[]{1, 2, 3};
        testUser.setTotpSecretEncrypted(encryptedSecret);
        lenient().when(userRepository.findByUsername("alice")).thenReturn(Optional.of(testUser));
        lenient().when(sessionKeyStore.getKey()).thenReturn(masterKey);
        lenient().when(encryptionService.decrypt(eq(encryptedSecret), eq(masterKey)))
                .thenAnswer(inv -> "TESTSECRET".getBytes());
        lenient().when(totpProvider.findMatchingTimeStep(eq("TESTSECRET"), any())).thenReturn(OptionalLong.empty());
    }

    private void codeIsFromStep(String code, long step) {
        lenient().when(totpProvider.findMatchingTimeStep("TESTSECRET", code)).thenReturn(OptionalLong.of(step));
    }

    @Test
    void isValidCode_sameCodeTwice_secondIsRejected() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);

        assertThat(totpService.isValidCode("111111", "alice")).isTrue();
        assertThatThrownBy(() -> totpService.isValidCode("111111", "alice"))
                .isInstanceOf(CodeAlreadyUsedException.class)
                .isInstanceOf(InvalidOtpException.class);
    }

    @Test
    void isValidCode_replayedCode_doesNotCountAsAFailure() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        assertThat(totpService.isValidCode("111111", "alice")).isTrue();

        // Ten replays of the user's own valid code must never trigger the five-failure lockout.
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> totpService.isValidCode("111111", "alice"))
                    .isInstanceOf(CodeAlreadyUsedException.class);
        }
        codeIsFromStep("222222", 51);
        assertThat(totpService.isValidCode("222222", "alice")).isTrue();
    }

    @Test
    void isValidCode_newerStepAccepted_olderOrEqualStepRejected() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        codeIsFromStep("222222", 51);
        codeIsFromStep("000049", 49);

        assertThat(totpService.isValidCode("111111", "alice")).isTrue();
        assertThat(totpService.isValidCode("222222", "alice")).isTrue();
        assertThatThrownBy(() -> totpService.isValidCode("000049", "alice")).isInstanceOf(CodeAlreadyUsedException.class);
        assertThatThrownBy(() -> totpService.isValidCode("111111", "alice")).isInstanceOf(CodeAlreadyUsedException.class);
    }

    @Test
    void confirmSetup_recordsStep_soTheSetupCodeCannotBeReplayed() {
        stubStoredSecret();
        testUser.setTotpSecretEncrypted(null);
        when(totpProvider.generateSecret()).thenReturn("TESTSECRET");
        when(totpProvider.getQrCodeUri(any(), any(), any())).thenReturn("otpauth://...");
        when(encryptionService.encrypt(any(), any())).thenReturn(new byte[]{1, 2, 3});
        codeIsFromStep("111111", 50);

        totpService.initiateSetup("alice");
        totpService.confirmSetup("111111", "alice");

        // The vault now has a stored secret; the same code must not reveal anything.
        testUser.setTotpSecretEncrypted(new byte[]{1, 2, 3});
        assertThatThrownBy(() -> totpService.isValidCode("111111", "alice")).isInstanceOf(CodeAlreadyUsedException.class);
    }

    @Test
    void isValidCode_twoThreadsWithTheSameCode_exactlyOneIsAccepted() throws Exception {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<Boolean> a = pool.submit(() -> { go.await(); return attempt(); });
            Future<Boolean> b = pool.submit(() -> { go.await(); return attempt(); });
            go.countDown();

            int accepted = (a.get() ? 1 : 0) + (b.get() ? 1 : 0);
            assertThat(accepted).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean attempt() {
        try {
            return totpService.isValidCode("111111", "alice");
        } catch (CodeAlreadyUsedException e) {
            return false;
        }
    }

    @Test
    void isValidCode_afterFiveFailures_rejectsEvenACorrectCode() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        for (int i = 0; i < TotpService.MAX_FAILED_CODES; i++) {
            assertThat(totpService.isValidCode("000000", "alice")).isFalse();
        }

        assertThatThrownBy(() -> totpService.isValidCode("111111", "alice"))
                .isInstanceOf(TooManyCodeAttemptsException.class);
        assertThatThrownBy(() -> totpService.isValidCode("000000", "alice"))
                .isInstanceOf(TooManyCodeAttemptsException.class);
    }

    @Test
    void isValidCode_lockoutEndsWhenTheWindowPasses() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        for (int i = 0; i < TotpService.MAX_FAILED_CODES; i++) {
            totpService.isValidCode("000000", "alice");
        }
        clock.advance(TotpService.FAILURE_WINDOW.plusSeconds(1));

        assertThat(totpService.isValidCode("111111", "alice")).isTrue();
    }

    @Test
    void isValidCode_successResetsTheFailureCount() {
        stubStoredSecret();
        codeIsFromStep("111111", 50);
        codeIsFromStep("222222", 51);
        for (int i = 0; i < TotpService.MAX_FAILED_CODES - 1; i++) {
            totpService.isValidCode("000000", "alice");
        }
        assertThat(totpService.isValidCode("111111", "alice")).isTrue();

        // Four more failures are tolerated only because the success cleared the earlier four.
        for (int i = 0; i < TotpService.MAX_FAILED_CODES - 1; i++) {
            assertThat(totpService.isValidCode("000000", "alice")).isFalse();
        }
        assertThat(totpService.isValidCode("222222", "alice")).isTrue();
    }

    @Test
    void failureLimitIsPerUser() {
        stubStoredSecret();
        for (int i = 0; i < TotpService.MAX_FAILED_CODES; i++) {
            totpService.isValidCode("000000", "alice");
        }
        VaultUser bob = VaultUser.builder().id(2L).username("bob").email("bob@example.com")
                .masterPasswordHash("h").pbkdf2Salt(new byte[16]).createdAt(LocalDateTime.now()).build();
        bob.setTotpSecretEncrypted(new byte[]{9});
        when(userRepository.findByUsername("bob")).thenReturn(Optional.of(bob));
        when(encryptionService.decrypt(eq(bob.getTotpSecretEncrypted()), eq(masterKey)))
                .thenReturn("TESTSECRET".getBytes());

        assertThat(totpService.isValidCode("000000", "bob")).isFalse();
    }

    /** A clock the test can move forward. */
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));

        void advance(Duration d) {
            now.updateAndGet(i -> i.plus(d));
        }

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    }
}
