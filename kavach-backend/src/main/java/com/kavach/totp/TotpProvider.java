package com.kavach.totp;

import java.util.OptionalLong;

public interface TotpProvider {
    String generateSecret();
    String getQrCodeUri(String secret, String account, String issuer);

    /**
     * The 30-second time step the code belongs to, or empty when the code is not valid for
     * the secret within the allowed clock-skew window. Callers use the step for replay
     * protection.
     */
    OptionalLong findMatchingTimeStep(String secret, String code);
}
