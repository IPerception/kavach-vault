package com.kavach.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProfilesTest {

    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(strings = {"a", "Anita", "x-1", "a_b", "9lives", "abcdefghijklmnopqrstuvwxyz012345"})
    void acceptsValidNames(String name) {
        assertThat(Profiles.nameProblem(name)).isNull();
        assertThat(Profiles.isValidName(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-a", "_a", "a b", "a.b", "a/b", "a\\b", "..", "abcdefghijklmnopqrstuvwxyz0123456",
            "caf\u00e9", "a:b"})
    void rejectsInvalidNames(String name) {
        assertThat(Profiles.nameProblem(name)).contains("profile name");
    }

    @Test
    void rejectsNull() {
        assertThat(Profiles.nameProblem(null)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CON", "con", "Prn", "AUX", "nul", "COM1", "com9", "LPT1", "lpt9"})
    void rejectsReservedNamesIgnoringCase(String name) {
        assertThat(Profiles.nameProblem(name)).contains("reserved");
    }

    @Test
    void reservedLookalikesAreFine() {
        assertThat(Profiles.isValidName("COM0")).isTrue();
        assertThat(Profiles.isValidName("COM10")).isTrue();
        assertThat(Profiles.isValidName("console")).isTrue();
    }

    @Test
    void dataDirForIsUnderTheProfilesFolder() {
        Path dir = new Profiles(root).dataDirFor("Anita");
        assertThat(dir).isEqualTo(root.resolve("profiles").resolve("Anita").toAbsolutePath().normalize());
    }

    @Test
    void dataDirForRefusesTraversal() {
        Profiles profiles = new Profiles(root);
        assertThatThrownBy(() -> profiles.dataDirFor("..\\x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> profiles.dataDirFor("../x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> profiles.dataDirFor("..")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> profiles.dataDirFor("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rootOfReversesDataDirFor() {
        Profiles profiles = new Profiles(root);
        assertThat(Profiles.rootOf(profiles.dataDirFor("Anita"))).isEqualTo(root.toAbsolutePath().normalize());
    }

    @Test
    void createMakesTheFolderAndPropertiesFile() throws IOException {
        Profiles profiles = new Profiles(root);
        Path dir = profiles.create("Anita");

        assertThat(dir).isDirectory();
        assertThat(dir.resolve("profile.properties")).content().contains("port=8080");
        assertThat(profiles.preferredPort("Anita")).hasValue(8080);
        assertThat(profiles.list()).containsExactly("Anita");
    }

    @Test
    void createRejectsInvalidAndDuplicateIgnoringCase() throws IOException {
        Profiles profiles = new Profiles(root);
        profiles.create("Anita");

        assertThatThrownBy(() -> profiles.create("anita"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already exists");
        assertThatThrownBy(() -> profiles.create("bad name")).isInstanceOf(IllegalArgumentException.class);
        assertThat(profiles.list()).containsExactly("Anita");
    }

    @Test
    void portsAreAllocatedLowestFreeFirst() throws IOException {
        Profiles profiles = new Profiles(root);
        profiles.create("a");
        profiles.create("b");
        profiles.create("c");
        assertThat(profiles.preferredPort("a")).hasValue(8080);
        assertThat(profiles.preferredPort("b")).hasValue(8090);
        assertThat(profiles.preferredPort("c")).hasValue(8100);

        // a freed port is reused: the lowest free one wins, not the next after the highest
        Files.delete(profiles.dataDirFor("b").resolve("profile.properties"));
        Files.delete(profiles.dataDirFor("b"));
        profiles.create("d");
        assertThat(profiles.preferredPort("d")).hasValue(8090);
    }

    @Test
    void fullRangeLeavesNoPreferredPort() throws IOException {
        Profiles profiles = new Profiles(root);
        for (int i = 0; i < 12; i++) {
            profiles.create("p" + i);
        }
        assertThat(profiles.preferredPort("p11")).hasValue(8190);

        profiles.create("overflow");

        assertThat(profiles.preferredPort("overflow")).isEmpty();
        assertThat(profiles.dataDirFor("overflow").resolve("profile.properties")).exists();
    }

    @Test
    void listIgnoresJunkAndSortsIgnoringCase() throws IOException {
        Path base = root.resolve("profiles");
        Files.createDirectories(base.resolve("bob"));
        Files.createDirectories(base.resolve("Anita"));
        Files.createDirectories(base.resolve("not a name"));
        Files.createDirectories(base.resolve("CON"));
        Files.writeString(base.resolve("stray-file"), "x");

        assertThat(new Profiles(root).list()).containsExactly("Anita", "bob");
    }

    @Test
    void listIsEmptyWithoutAProfilesFolder() {
        assertThat(new Profiles(root).list()).isEmpty();
    }

    @Test
    void findReturnsTheStoredSpelling() throws IOException {
        Profiles profiles = new Profiles(root);
        profiles.create("Anita");
        assertThat(profiles.find("ANITA")).contains("Anita");
        assertThat(profiles.find("bob")).isEmpty();
        assertThat(profiles.find(null)).isEmpty();
    }

    @Test
    void preferredPortIgnoresJunkInPropertiesFile() throws IOException {
        Profiles profiles = new Profiles(root);
        Path dir = profiles.create("a");
        Files.writeString(dir.resolve("profile.properties"), "port=banana\n");
        assertThat(profiles.preferredPort("a")).isEmpty();
        Files.delete(dir.resolve("profile.properties"));
        assertThat(profiles.preferredPort("a")).isEmpty();
    }
}
