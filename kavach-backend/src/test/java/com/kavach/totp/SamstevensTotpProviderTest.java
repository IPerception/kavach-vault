package com.kavach.totp;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import org.junit.jupiter.api.Test;

import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;

class SamstevensTotpProviderTest {

    private static final long NOW_SECONDS = 1_800_000_010L;
    private static final long STEP = Math.floorDiv(NOW_SECONDS, 30L);

    private final SamstevensTotpProvider provider = new SamstevensTotpProvider(() -> NOW_SECONDS);
    private final String secret = new DefaultSecretGenerator().generate();

    private String code(long step) throws Exception {
        return new DefaultCodeGenerator().generate(secret, step);
    }

    @Test
    void reportsTheStepOfTheMatchingCode() throws Exception {
        assertThat(provider.findMatchingTimeStep(secret, code(STEP))).isEqualTo(OptionalLong.of(STEP));
        assertThat(provider.findMatchingTimeStep(secret, code(STEP - 1))).isEqualTo(OptionalLong.of(STEP - 1));
        assertThat(provider.findMatchingTimeStep(secret, code(STEP + 1))).isEqualTo(OptionalLong.of(STEP + 1));
    }

    @Test
    void rejectsCodesOutsideTheOneStepWindow() throws Exception {
        assertThat(provider.findMatchingTimeStep(secret, code(STEP - 2))).isEmpty();
        assertThat(provider.findMatchingTimeStep(secret, code(STEP + 2))).isEmpty();
    }

    @Test
    void rejectsGarbageAndNull() {
        assertThat(provider.findMatchingTimeStep(secret, "abcdef")).isEmpty();
        assertThat(provider.findMatchingTimeStep(secret, "")).isEmpty();
        assertThat(provider.findMatchingTimeStep(secret, null)).isEmpty();
    }
}
