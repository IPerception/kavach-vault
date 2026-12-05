package com.kavach.desktop;

import com.kavach.config.PortSelector;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * What a second launch does when the vault is already running: open the browser at the
 * running instance's URL (from kavach.port) instead of starting another server.
 */
public final class SecondLaunch {

    private SecondLaunch() {
    }

    /** How long a second launch waits for a starting instance to write its address. */
    static final Duration STARTUP_WAIT = Duration.ofSeconds(30);
    private static final Duration POLL = Duration.ofMillis(250);

    /** Waits for the sleeping step; injectable so tests do not really wait. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    /** Returns the process exit code: 0 when the running instance was found, 1 otherwise. */
    public static int run(Path dataDir, BrowserOpener opener, PrintStream out) {
        return run(dataDir, opener, out, STARTUP_WAIT, d -> Thread.sleep(d));
    }

    /**
     * The lock is taken before the server starts, so a launch made while the first one is
     * still starting finds no kavach.port yet. Wait for it rather than give up: a double-click
     * on Kavach.exe should always end with a browser tab.
     */
    static int run(Path dataDir, BrowserOpener opener, PrintStream out,
                   Duration maxWait, Sleeper sleeper) {
        Path portFile = PortSelector.portFileIn(dataDir);
        String url = readUrl(portFile);
        long waitedMs = 0;
        try {
            while (url == null && waitedMs < maxWait.toMillis()) {
                sleeper.sleep(POLL);
                waitedMs += POLL.toMillis();
                url = readUrl(portFile);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (url == null) {
            out.println("Kavach is already running for " + dataDir
                    + " but its address is not known (" + portFile.getFileName()
                    + " did not appear). Start it again in a moment.");
            return 1;
        }
        if (!opener.open(url)) {
            out.println("Kavach is already running. Open " + BrowserOpener.forBrowser(url)
                    + " in your browser.");
        }
        return 0;
    }

    private static String readUrl(Path portFile) {
        try {
            if (Files.exists(portFile)) {
                String url = Files.readString(portFile).trim();
                return url.isEmpty() ? null : url;
            }
        } catch (IOException e) {
            // not readable yet (being written): try again on the next poll
        }
        return null;
    }
}
