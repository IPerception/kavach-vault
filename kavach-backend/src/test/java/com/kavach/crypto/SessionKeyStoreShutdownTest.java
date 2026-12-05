package com.kavach.crypto;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;

class SessionKeyStoreShutdownTest {

    @Test
    void keyIsClearedWhenTheApplicationContextCloses() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(SessionKeyStore.class);
        SessionKeyStore store = context.getBean(SessionKeyStore.class);
        store.startSession(new SecretKeySpec(new byte[32], "AES"));
        byte[] held = store.rawKey;
        held[0] = 7; // proves the array we watch is the live one, not a copy
        assertThat(store.isUnlocked()).isTrue();

        context.close();

        assertThat(store.isUnlocked()).isFalse();
        assertThat(held).containsOnly(0);
    }
}
