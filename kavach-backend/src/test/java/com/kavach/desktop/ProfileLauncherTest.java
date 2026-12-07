package com.kavach.desktop;

import com.kavach.desktop.ProfileSelection.Choice;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

class ProfileLauncherTest {

    private static UnaryOperator<String> props(Map<String, String> map) {
        return map::get;
    }

    @Test
    void packagedLauncherIsUsedWhenJpackageAppPathIsSet() {
        Optional<List<String>> cmd = ProfileLauncher.command(
                props(Map.of("jpackage.app-path", "C:\\Apps\\Kavach\\Kavach.exe",
                        "sun.java.command", "C:\\Apps\\Kavach\\app\\kavach.jar")),
                Optional.of("C:\\Apps\\Kavach\\runtime\\bin\\java.exe"), "--profile=Anita");

        assertThat(cmd).contains(List.of("C:\\Apps\\Kavach\\Kavach.exe", "--profile=Anita"));
    }

    @Test
    void jarRunIsRestartedWithTheSameJavaAndNativeAccess() {
        Optional<List<String>> cmd = ProfileLauncher.command(
                props(Map.of("sun.java.command", "kavach.jar --spring.foo=bar")),
                Optional.of("/usr/lib/jvm/java/bin/java"), "--new-profile=Bob");

        String absJar = Path.of("kavach.jar").toAbsolutePath().toString();
        assertThat(cmd).contains(List.of("/usr/lib/jvm/java/bin/java", "--enable-native-access=ALL-UNNAMED",
                "-jar", absJar, "--new-profile=Bob"));
    }

    @Test
    void jarPathWithSpacesIsKeptWhole() {
        Optional<List<String>> cmd = ProfileLauncher.command(
                props(Map.of("sun.java.command", "C:\\Program Files\\Kavach\\kavach.jar --x=1")),
                Optional.of("java"), "--profile=a");

        assertThat(cmd).isPresent();
        assertThat(cmd.get().get(3)).endsWith("kavach.jar").contains("Program Files");
    }

    @Test
    void unsupportedWhenNeitherLauncherNorJar() {
        assertThat(ProfileLauncher.command(props(Map.of("sun.java.command", "com.kavach.KavachApplication")),
                Optional.of("java"), "--profile=a")).isEmpty();
        assertThat(ProfileLauncher.command(props(Map.of()), Optional.of("java"), "--profile=a")).isEmpty();
    }

    @Test
    void unsupportedWhenTheJavaExecutableIsUnknown() {
        assertThat(ProfileLauncher.command(props(Map.of("sun.java.command", "kavach.jar")),
                Optional.empty(), "--profile=a")).isEmpty();
    }

    @Test
    void argForMapsChoices() {
        assertThat(ProfileLauncher.argFor(new Choice.Open("Anita"))).isEqualTo("--profile=Anita");
        assertThat(ProfileLauncher.argFor(new Choice.New("Bob"))).isEqualTo("--new-profile=Bob");
        assertThat(ProfileLauncher.argFor(new Choice.Cancel())).isNull();
    }

    @Test
    void trayTooltipNamesTheProfile() {
        assertThat(KavachTray.tooltip("Anita")).isEqualTo("Kavach - Anita");
        assertThat(KavachTray.tooltip(null)).isEqualTo("Kavach");
        assertThat(KavachTray.tooltip("")).isEqualTo("Kavach");
    }
}
