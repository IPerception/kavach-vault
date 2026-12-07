package com.kavach.desktop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starts another Kavach process for a profile (tray "Switch profile..."). A profile that is
 * already running takes the normal second-launch path: the new process opens the browser at
 * it and exits.
 */
public final class ProfileLauncher {

    private static final Logger log = LoggerFactory.getLogger(ProfileLauncher.class);
    private static final Pattern JAR_COMMAND = Pattern.compile("^(.+?\\.jar)(\\s.*)?$", Pattern.CASE_INSENSITIVE);

    private ProfileLauncher() {
    }

    /** --profile=<name> or, for a profile that does not exist yet, --new-profile=<name>. */
    public static String argFor(ProfileSelection.Choice choice) {
        if (choice instanceof ProfileSelection.Choice.Open open) {
            return "--profile=" + open.name();
        }
        if (choice instanceof ProfileSelection.Choice.New created) {
            return "--new-profile=" + created.name();
        }
        return null;
    }

    /**
     * The command that starts Kavach with the given profile argument, or empty when this
     * process cannot be started again (neither a packaged launcher nor a jar).
     *
     * @param property reads a system property (injected for tests)
     * @param javaExe  this JVM's own executable, as reported by ProcessHandle
     */
    public static Optional<List<String>> command(UnaryOperator<String> property,
                                                 Optional<String> javaExe, String profileArg) {
        String appPath = property.apply("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            return Optional.of(List.of(appPath, profileArg));
        }
        String javaCommand = property.apply("sun.java.command");
        if (javaCommand != null && javaExe.isPresent()) {
            Matcher m = JAR_COMMAND.matcher(javaCommand.trim());
            if (m.matches()) {
                String jar = Path.of(m.group(1)).toAbsolutePath().toString();
                return Optional.of(List.of(javaExe.get(), "--enable-native-access=ALL-UNNAMED",
                        "-jar", jar, profileArg));
            }
        }
        return Optional.empty();
    }

    /** The command for this running process. */
    public static Optional<List<String>> commandForThisProcess(String profileArg) {
        return command(System::getProperty, ProcessHandle.current().info().command(), profileArg);
    }

    /** True when "Switch profile..." can work in this process. */
    public static boolean isSupported() {
        return commandForThisProcess("--profile=x").isPresent();
    }

    /** Starts the process detached from this one; output is discarded. False when it cannot. */
    public static boolean launch(String profileArg) {
        Optional<List<String>> command = commandForThisProcess(profileArg);
        if (command.isEmpty()) {
            return false;
        }
        try {
            new ProcessBuilder(command.get())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return true;
        } catch (IOException e) {
            log.warn("Could not start Kavach for {}: {}", profileArg, e.toString());
            return false;
        }
    }
}
