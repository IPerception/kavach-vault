package com.kavach.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class InstanceLockTest {

    @TempDir
    Path dataDir;

    @Test
    void secondAcquireIsRefusedWhileHeld() throws Exception {
        try (InstanceLock first = InstanceLock.tryAcquire(dataDir).orElseThrow()) {
            Optional<InstanceLock> second = InstanceLock.tryAcquire(dataDir);

            assertThat(second).isEmpty();
            assertThat(dataDir.resolve(InstanceLock.LOCK_FILE)).exists();
            assertThat(first).isNotNull();
        }
    }

    @Test
    void canBeAcquiredAgainAfterClose() throws Exception {
        InstanceLock.tryAcquire(dataDir).orElseThrow().close();

        try (InstanceLock again = InstanceLock.tryAcquire(dataDir).orElseThrow()) {
            assertThat(again).isNotNull();
        }
    }

    @Test
    void differentDataDirsDoNotConflict(@TempDir Path other) throws Exception {
        try (InstanceLock a = InstanceLock.tryAcquire(dataDir).orElseThrow();
             InstanceLock b = InstanceLock.tryAcquire(other).orElseThrow()) {
            assertThat(a).isNotSameAs(b);
        }
    }
}
