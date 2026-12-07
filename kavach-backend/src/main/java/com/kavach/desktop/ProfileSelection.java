package com.kavach.desktop;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * Decides, before Spring starts, which vault this process runs (the launch rules R1-R3 in
 * docs/notes/profiles-plan.md). Pure: no system properties, no UI; the picker is injected.
 */
public final class ProfileSelection {

    private static final String PROFILE_ARG = "--profile=";
    private static final String NEW_PROFILE_ARG = "--new-profile=";

    private ProfileSelection() {
    }

    /** What the user picked in the chooser. */
    public sealed interface Choice {
        record Open(String name) implements Choice {
        }

        record New(String name) implements Choice {
        }

        record Cancel() implements Choice {
        }
    }

    /** Asks the user which profile to use (the Swing picker; a fake in tests). */
    @FunctionalInterface
    public interface Chooser {
        Choice choose(Profiles profiles);
    }

    public sealed interface Result {
    }

    /**
     * name and preferredPort are null in the explicit-data-dir case (R1: no profile). certDir is
     * where kavach.p12 and tls.key live; remainingArgs are the args without the profile flags.
     */
    public record Selected(String name, Path dataDir, Path certDir, Integer preferredPort,
                           String[] remainingArgs) implements Result {
    }

    /** The user closed the picker; exit quietly. */
    public record Cancelled() implements Result {
    }

    public record Failed(String message) implements Result {
    }

    public static Result resolve(String[] args, Path root, String explicitDataDir,
                                 boolean interactive, Chooser chooser) {
        String profileArg = null;
        String newProfileArg = null;
        List<String> remaining = new ArrayList<>();
        for (String arg : args) {
            if (arg.startsWith(NEW_PROFILE_ARG)) {
                newProfileArg = arg.substring(NEW_PROFILE_ARG.length());
            } else if (arg.startsWith(PROFILE_ARG)) {
                profileArg = arg.substring(PROFILE_ARG.length());
            } else {
                remaining.add(arg);
            }
        }
        String[] remainingArgs = remaining.toArray(new String[0]);

        // R1: an explicit data directory (tests, the e2e harness, dev) is used as-is.
        if (explicitDataDir != null) {
            Path dir = Path.of(explicitDataDir);
            return new Selected(null, dir, dir, null, remainingArgs);
        }

        if (profileArg != null && newProfileArg != null) {
            return new Failed("Use either --profile=<name> or --new-profile=<name>, not both.");
        }

        Profiles profiles = new Profiles(root);
        try {
            if (profileArg != null) {
                return open(profiles, profileArg, remainingArgs);
            }
            if (newProfileArg != null) {
                return create(profiles, newProfileArg, remainingArgs);
            }
            if (!interactive) {
                return new Failed("No profile given. Use --profile=<name> to open an existing profile "
                        + "or --new-profile=<name> to create one.");
            }
            Choice choice = chooser.choose(profiles);
            if (choice instanceof Choice.Open open) {
                return open(profiles, open.name(), remainingArgs);
            }
            if (choice instanceof Choice.New created) {
                return create(profiles, created.name(), remainingArgs);
            }
            return new Cancelled();
        } catch (IOException | RuntimeException e) {
            return new Failed("Could not set up the profile: " + e.getMessage());
        }
    }

    private static Result open(Profiles profiles, String name, String[] remainingArgs) {
        String problem = Profiles.nameProblem(name);
        if (problem != null) {
            return new Failed(problem);
        }
        String stored = profiles.find(name).orElse(null);
        if (stored == null) {
            return new Failed("There is no profile named \"" + name + "\". Existing profiles: "
                    + (profiles.list().isEmpty() ? "none" : String.join(", ", profiles.list()))
                    + ". To create one, use --new-profile=" + name + ".");
        }
        return selected(profiles, stored, remainingArgs);
    }

    private static Result create(Profiles profiles, String name, String[] remainingArgs) throws IOException {
        String problem = Profiles.nameProblem(name);
        if (problem != null) {
            return new Failed(problem);
        }
        if (profiles.find(name).isPresent()) {
            return new Failed("A profile named \"" + profiles.find(name).get() + "\" already exists. "
                    + "Use --profile=" + profiles.find(name).get() + " to open it.");
        }
        profiles.create(name);
        return selected(profiles, name, remainingArgs);
    }

    private static Result selected(Profiles profiles, String name, String[] remainingArgs) {
        OptionalInt port = profiles.preferredPort(name);
        Path dir = profiles.dataDirFor(name);
        return new Selected(name, dir, profiles.root(), port.isPresent() ? port.getAsInt() : null,
                remainingArgs);
    }
}
