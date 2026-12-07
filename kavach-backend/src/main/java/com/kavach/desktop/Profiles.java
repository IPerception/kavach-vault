package com.kavach.desktop;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The profiles of one Kavach installation: one folder per profile under
 * {@code <root>/profiles/<name>/}, each a complete vault. The root (normally ~/.kavach) holds
 * only machine-wide files (the TLS certificate). A profile name reaches the file system only
 * through {@link #dataDirFor}, which validates it and checks the result stays inside the
 * profiles folder.
 */
public final class Profiles {

    public static final String PROFILES_DIR = "profiles";
    public static final String PROPERTIES_FILE = "profile.properties";

    /** Shown wherever a name is rejected. */
    public static final String NAME_RULE = "A profile name is 1 to 32 letters, digits, '-' or '_', "
            + "and starts with a letter or digit.";

    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$");
    private static final Pattern RESERVED = Pattern.compile("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$");

    private static final int FIRST_PORT = 8080;
    private static final int LAST_PORT = 8190;
    private static final int PORT_STEP = 10;

    private final Path root;

    public Profiles(Path root) {
        this.root = root;
    }

    public Path root() {
        return root;
    }

    /** The installation root for a profile data directory made by {@link #dataDirFor}. */
    public static Path rootOf(Path profileDataDir) {
        return profileDataDir.toAbsolutePath().getParent().getParent();
    }

    /** Null when the name is acceptable, else a message saying why not. */
    public static String nameProblem(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return "\"" + (name == null ? "" : name) + "\" is not a valid profile name. " + NAME_RULE;
        }
        if (RESERVED.matcher(name).matches()) {
            return "\"" + name + "\" is reserved by Windows and cannot be used as a profile name.";
        }
        return null;
    }

    public static boolean isValidName(String name) {
        return nameProblem(name) == null;
    }

    /** root/profiles/name; throws IllegalArgumentException for an invalid name or an escape. */
    public Path dataDirFor(String name) {
        String problem = nameProblem(name);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        Path base = root.resolve(PROFILES_DIR).toAbsolutePath().normalize();
        Path dir = base.resolve(name).normalize();
        if (!dir.startsWith(base) || dir.equals(base)) {
            throw new IllegalArgumentException("\"" + name + "\" is not a valid profile name. " + NAME_RULE);
        }
        return dir;
    }

    /** Existing profiles (folders with a valid name), sorted ignoring case. */
    public List<String> list() {
        Path base = root.resolve(PROFILES_DIR);
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(base)) {
            List<String> names = new ArrayList<>();
            children.filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString())
                    .filter(Profiles::isValidName)
                    .forEach(names::add);
            names.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(String::compareTo));
            return names;
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The stored spelling of an existing profile, matched ignoring case. */
    public Optional<String> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return list().stream().filter(p -> p.equalsIgnoreCase(name)).findFirst();
    }

    /**
     * Creates the folder and profile.properties (port = lowest of 8080..8190 step 10 not used
     * by another profile; none when all are taken). Throws IllegalArgumentException for an
     * invalid or duplicate name, IOException when the folder cannot be written.
     */
    public Path create(String name) throws IOException {
        Path dir = dataDirFor(name);
        if (find(name).isPresent()) {
            throw new IllegalArgumentException("A profile named \"" + find(name).get()
                    + "\" already exists (names are not case sensitive).");
        }
        OptionalInt port = lowestFreePort();
        Files.createDirectories(dir);
        Properties props = new Properties();
        port.ifPresent(p -> props.setProperty("port", String.valueOf(p)));
        try (Writer out = Files.newBufferedWriter(dir.resolve(PROPERTIES_FILE), StandardCharsets.ISO_8859_1)) {
            props.store(out, null);
        }
        return dir;
    }

    /** The port stored for the profile, if any. */
    public OptionalInt preferredPort(String name) {
        Path file = dataDirFor(name).resolve(PROPERTIES_FILE);
        if (!Files.isRegularFile(file)) {
            return OptionalInt.empty();
        }
        Properties props = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
            props.load(in);
            return OptionalInt.of(Integer.parseInt(props.getProperty("port", "").trim()));
        } catch (IOException | IllegalArgumentException e) {
            return OptionalInt.empty();
        }
    }

    private OptionalInt lowestFreePort() {
        Set<Integer> used = new HashSet<>();
        for (String other : list()) {
            preferredPort(other).ifPresent(used::add);
        }
        for (int port = FIRST_PORT; port <= LAST_PORT; port += PORT_STEP) {
            if (!used.contains(port)) {
                return OptionalInt.of(port);
            }
        }
        return OptionalInt.empty();
    }
}
