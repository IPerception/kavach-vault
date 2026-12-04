package com.kavach.totp;

import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.time.TimeProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class TotpConfig {

    /** The clock TOTP codes are checked against; a bean so tests can replace it. */
    @Bean
    TimeProvider totpTimeProvider() {
        return new SystemTimeProvider();
    }
}
