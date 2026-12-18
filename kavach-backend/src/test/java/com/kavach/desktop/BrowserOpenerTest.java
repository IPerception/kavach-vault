package com.kavach.desktop;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BrowserOpenerTest {

    private final List<URI> opened = new ArrayList<>();

    @Test
    void opensTheUrlWhenEnabled() {
        BrowserOpener opener = new BrowserOpener(true, uri -> opened.add(uri));

        assertThat(opener.open("https://127.0.0.1:8080")).isTrue();
        assertThat(opened).containsExactly(URI.create("https://kavach.localhost:8080"));
    }

    @Test
    void doesNothingWhenDisabled() {
        BrowserOpener opener = new BrowserOpener(false, uri -> opened.add(uri));

        assertThat(opener.open("https://127.0.0.1:8080")).isFalse();
        assertThat(opened).isEmpty();
    }

    @Test
    void reportsFalseWhenNoDesktopBrowser() {
        BrowserOpener opener = new BrowserOpener(true, uri -> false);

        assertThat(opener.open("https://127.0.0.1:8080")).isFalse();
    }

    @Test
    void swallowsLauncherFailures() {
        BrowserOpener opener = new BrowserOpener(true, uri -> {
            throw new java.awt.HeadlessException();
        });

        assertThat(opener.open("https://127.0.0.1:8080")).isFalse();
    }

    @Test
    void showsKavachLocalhostToTheUserButLeavesOtherHostsAlone() {
        assertThat(BrowserOpener.forBrowser("https://127.0.0.1:8090")).isEqualTo("https://kavach.localhost:8090");
        assertThat(BrowserOpener.forBrowser("http://127.0.0.1:8080/x")).isEqualTo("http://kavach.localhost:8080/x");
        assertThat(BrowserOpener.forBrowser("https://127.0.0.10:8080")).isEqualTo("https://127.0.0.10:8080");
        assertThat(BrowserOpener.forBrowser("https://localhost:8080")).isEqualTo("https://localhost:8080");
    }
}
