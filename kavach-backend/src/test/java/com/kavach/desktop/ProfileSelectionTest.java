package com.kavach.desktop;

import com.kavach.desktop.ProfileSelection.Choice;
import com.kavach.desktop.ProfileSelection.Failed;
import com.kavach.desktop.ProfileSelection.Result;
import com.kavach.desktop.ProfileSelection.Selected;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ProfileSelectionTest {

    @TempDir
    Path root;

    private static final ProfileSelection.Chooser NO_CHOOSER = p -> {
        throw new AssertionError("the chooser must not be called");
    };

    private static Selected selected(Result r) {
        assertThat(r).isInstanceOf(Selected.class);
        return (Selected) r;
    }

    private static String failure(Result r) {
        assertThat(r).isInstanceOf(Failed.class);
        return ((Failed) r).message();
    }

    @Test
    void explicitDataDirWinsAndMeansNoProfile() {
        Path explicit = root.resolve("explicit");
        Selected s = selected(ProfileSelection.resolve(new String[]{"--server.port=0"}, root,
                explicit.toString(), false, NO_CHOOSER));

        assertThat(s.name()).isNull();
        assertThat(s.dataDir()).isEqualTo(explicit);
        assertThat(s.certDir()).isEqualTo(explicit);
        assertThat(s.preferredPort()).isNull();
        assertThat(s.remainingArgs()).containsExactly("--server.port=0");
    }

    @Test
    void explicitDataDirIgnoresProfileFlagsButStripsThem() {
        Selected s = selected(ProfileSelection.resolve(new String[]{"--profile=Nope"}, root,
                root.resolve("x").toString(), true, NO_CHOOSER));
        assertThat(s.name()).isNull();
        assertThat(s.remainingArgs()).isEmpty();
    }

    @Test
    void existingProfileIsOpenedAndArgsAreStripped() throws IOException {
        new Profiles(root).create("Anita");

        Selected s = selected(ProfileSelection.resolve(new String[]{"--profile=anita", "--other=1"}, root,
                null, false, NO_CHOOSER));

        assertThat(s.name()).isEqualTo("Anita");
        assertThat(s.dataDir()).isEqualTo(new Profiles(root).dataDirFor("Anita"));
        assertThat(s.certDir()).isEqualTo(root);
        assertThat(s.preferredPort()).isEqualTo(8080);
        assertThat(s.remainingArgs()).containsExactly("--other=1");
    }

    @Test
    void unknownProfileFailsAndIsNotCreated() throws IOException {
        new Profiles(root).create("Anita");

        String message = failure(ProfileSelection.resolve(new String[]{"--profile=Anitaa"}, root,
                null, true, NO_CHOOSER));

        assertThat(message).contains("no profile named \"Anitaa\"").contains("Anita").contains("--new-profile=Anitaa");
        assertThat(new Profiles(root).list()).containsExactly("Anita");
    }

    @Test
    void invalidProfileNameFails() {
        String message = failure(ProfileSelection.resolve(new String[]{"--profile=..\\x"}, root,
                null, false, NO_CHOOSER));
        assertThat(message).contains("not a valid profile name");
    }

    @Test
    void newProfileIsCreatedAndStarted() {
        Selected s = selected(ProfileSelection.resolve(new String[]{"--new-profile=Bob"}, root,
                null, false, NO_CHOOSER));

        assertThat(s.name()).isEqualTo("Bob");
        assertThat(s.dataDir()).isDirectory();
        assertThat(s.preferredPort()).isEqualTo(8080);
        assertThat(s.remainingArgs()).isEmpty();
        assertThat(new Profiles(root).list()).containsExactly("Bob");
    }

    @Test
    void newProfileFailsForInvalidOrExistingName() throws IOException {
        new Profiles(root).create("Bob");

        assertThat(failure(ProfileSelection.resolve(new String[]{"--new-profile=bob"}, root, null, false, NO_CHOOSER)))
                .contains("already exists").contains("--profile=Bob");
        assertThat(failure(ProfileSelection.resolve(new String[]{"--new-profile=CON"}, root, null, false, NO_CHOOSER)))
                .contains("reserved");
        assertThat(new Profiles(root).list()).containsExactly("Bob");
    }

    @Test
    void bothFlagsFail() {
        assertThat(failure(ProfileSelection.resolve(new String[]{"--profile=a", "--new-profile=b"}, root,
                null, true, NO_CHOOSER))).contains("not both");
    }

    @Test
    void zeroProfilesInteractiveOffersThePicker() {
        AtomicInteger calls = new AtomicInteger();
        Selected s = selected(ProfileSelection.resolve(new String[0], root, null, true, profiles -> {
            calls.incrementAndGet();
            assertThat(profiles.list()).isEmpty();
            return new Choice.New("First");
        }));

        assertThat(calls).hasValue(1);
        assertThat(s.name()).isEqualTo("First");
        assertThat(new Profiles(root).list()).containsExactly("First");
    }

    @Test
    void pickerOpenChoiceOpensTheProfile() throws IOException {
        new Profiles(root).create("Anita");
        Selected s = selected(ProfileSelection.resolve(new String[0], root, null, true,
                profiles -> new Choice.Open("Anita")));
        assertThat(s.name()).isEqualTo("Anita");
    }

    @Test
    void pickerNewChoiceWithTakenNameFails() throws IOException {
        new Profiles(root).create("Anita");
        String message = failure(ProfileSelection.resolve(new String[0], root, null, true,
                profiles -> new Choice.New("ANITA")));
        assertThat(message).contains("already exists");
    }

    @Test
    void nonInteractiveWithoutAFlagFailsNamingBothFlags() {
        String message = failure(ProfileSelection.resolve(new String[0], root, null, false, NO_CHOOSER));
        assertThat(message).contains("--profile=<name>").contains("--new-profile=<name>");
    }

    @Test
    void cancellingThePickerCancels() {
        Result r = ProfileSelection.resolve(new String[0], root, null, true, profiles -> new Choice.Cancel());
        assertThat(r).isInstanceOf(ProfileSelection.Cancelled.class);
        assertThat(new Profiles(root).list()).isEmpty();
    }
}
