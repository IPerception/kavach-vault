package com.kavach.desktop;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;

/**
 * Records a failure that happens in main() before Spring has set up logging (data folder,
 * instance lock, certificate). Kavach.exe has no console, so without this such a failure
 * would leave no trace. Appends to the same file the normal log uses.
 */
public final class StartupFailureLog {

    private StartupFailureLog() {
    }

    /** Appends the failure to logFile. Never throws: it runs while startup is already failing. */
    public static void append(Path logFile, Throwable failure) {
        try {
            StringWriter trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace));
            String entry = LocalDateTime.now() + " ERROR Kavach failed to start\n" + trace;
            Path dir = logFile.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Files.writeString(logFile, entry, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception | LinkageError ignored) {
            // Nothing more can be done; the original failure is rethrown by the caller.
        }
    }
}
