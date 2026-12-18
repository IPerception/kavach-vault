package com.kavach.desktop;

import com.kavach.config.PortSelector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SecondLaunchTest {

    @TempDir
    Path dataDir;

    private final List<URI> opened = new ArrayList<>();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(captured);

    @Test
    void opensTheRunningUrlAndExitsZero() throws Exception {
        Files.writeString(PortSelector.portFileIn(dataDir), "https://127.0.0.1:8090");

        int code = SecondLaunch.run(dataDir, new BrowserOpener(true, opened::add), out);

        assertThat(code).isZero();
        assertThat(opened).containsExactly(URI.create("https://kavach.localhost:8090"));
    }

    @Test
    void printsTheUrlWhenNoBrowserCanBeOpened() throws Exception {
        Files.writeString(PortSelector.portFileIn(dataDir), "https://127.0.0.1:8080\n");

        int code = SecondLaunch.run(dataDir, new BrowserOpener(true, uri -> false), out);

        assertThat(code).isZero();
        assertThat(captured.toString()).contains("https://kavach.localhost:8080");
    }

    @Test
    void failsWithAMessageWhenThePortFileNeverAppears() {
        List<Duration> slept = new ArrayList<>();

        int code = SecondLaunch.run(dataDir, new BrowserOpener(true, opened::add), out,
                Duration.ofSeconds(2), slept::add);

        assertThat(code).isNotZero();
        assertThat(opened).isEmpty();
        assertThat(captured.toString()).contains("already running");
        assertThat(slept).hasSize(8); // 2 s in 250 ms polls, then gives up
    }

    @Test
    void waitsForAnInstanceThatIsStillStarting() {
        Path portFile = PortSelector.portFileIn(dataDir);
        List<Duration> slept = new ArrayList<>();
        // The first instance writes its address during the third poll.
        SecondLaunch.Sleeper sleeper = d -> {
            slept.add(d);
            if (slept.size() == 3) {
                try {
                    Files.writeString(portFile, "https://127.0.0.1:8080");
                } catch (java.io.IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        };

        int code = SecondLaunch.run(dataDir, new BrowserOpener(true, opened::add), out,
                SecondLaunch.STARTUP_WAIT, sleeper);

        assertThat(code).isZero();
        assertThat(slept).hasSize(3);
        assertThat(opened).containsExactly(URI.create("https://kavach.localhost:8080"));
    }
}
