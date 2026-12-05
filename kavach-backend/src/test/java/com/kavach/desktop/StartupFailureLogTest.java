package com.kavach.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class StartupFailureLogTest {

    @TempDir
    Path dataDir;

    @Test
    void appendsTheFailureCreatingTheLogsFolder() throws Exception {
        Path logFile = dataDir.resolve("logs").resolve("kavach.log");

        StartupFailureLog.append(logFile, new IllegalStateException("certificate unreadable"));
        StartupFailureLog.append(logFile, new IllegalStateException("second failure"));

        String log = Files.readString(logFile);
        assertThat(log).contains("Kavach failed to start")
                .contains("certificate unreadable")
                .contains("second failure")
                .contains("StartupFailureLogTest");
    }

    @Test
    void neverThrowsWhenTheLogCannotBeWritten() throws Exception {
        // A regular file where the logs folder should be: the folder cannot be created.
        Files.writeString(dataDir.resolve("logs"), "not a folder");

        assertThatCode(() -> StartupFailureLog.append(dataDir.resolve("logs").resolve("kavach.log"),
                new RuntimeException("boom"))).doesNotThrowAnyException();
    }
}
