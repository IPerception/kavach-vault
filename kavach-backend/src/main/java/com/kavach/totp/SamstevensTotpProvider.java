package com.kavach.totp;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;
import dev.samstevens.totp.time.TimeProvider;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.OptionalLong;

@Component
class SamstevensTotpProvider implements TotpProvider {

    static final int TIME_PERIOD_SECONDS = 30;
    // Same window the library's DefaultCodeVerifier used: one step either side of now.
    static final int ALLOWED_DISCREPANCY = 1;

    private final SecretGenerator secretGenerator = new DefaultSecretGenerator();
    private final CodeGenerator codeGenerator = new DefaultCodeGenerator();
    private final TimeProvider timeProvider;

    SamstevensTotpProvider(TimeProvider timeProvider) {
        this.timeProvider = timeProvider;
    }

    @Override
    public String generateSecret() {
        return secretGenerator.generate();
    }

    @Override
    public String getQrCodeUri(String secret, String account, String issuer) {
        return new QrData.Builder()
                .secret(secret)
                .label(account)
                .issuer(issuer)
                .build()
                .getUri();
    }

    @Override
    public OptionalLong findMatchingTimeStep(String secret, String code) {
        if (code == null) {
            return OptionalLong.empty();
        }
        byte[] given = code.getBytes(StandardCharsets.UTF_8);
        long currentStep = Math.floorDiv(timeProvider.getTime(), (long) TIME_PERIOD_SECONDS);
        long matched = -1;
        boolean found = false;
        // Every candidate is compared, with no early exit, so timing does not reveal which
        // step (if any) matched.
        for (int i = -ALLOWED_DISCREPANCY; i <= ALLOWED_DISCREPANCY; i++) {
            long step = currentStep + i;
            String expected;
            try {
                expected = codeGenerator.generate(secret, step);
            } catch (CodeGenerationException e) {
                return OptionalLong.empty();
            }
            if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given)) {
                matched = step;
                found = true;
            }
        }
        return found ? OptionalLong.of(matched) : OptionalLong.empty();
    }
}
