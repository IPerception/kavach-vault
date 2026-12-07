package com.kavach.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

/**
 * Uses ports the OS hands out as free and a temp port file, never the default 8080 range or the real
 * kavach.port, so a Kavach instance running on this machine cannot make these tests fail.
 */
class PortSelectorTest {

    @TempDir
    Path tmp;

    private final List<ServerSocket> held = new ArrayList<>();
    private int[] ports;
    private Path portFile;
    private PortSelector selector;

    @BeforeEach
    void setUp() throws IOException {
        // Hold three OS-assigned ports at once so they are distinct, then release them;
        // each test re-occupies the ones it needs to be busy.
        for (int i = 0; i < 3; i++) {
            held.add(occupyLoopback(0));
        }
        ports = held.stream().mapToInt(ServerSocket::getLocalPort).toArray();
        releaseAll();
        portFile = tmp.resolve("kavach.port");
        selector = new PortSelector(ports, portFile);
    }

    @AfterEach
    void releaseAll() throws IOException {
        for (ServerSocket s : held) {
            s.close();
        }
        held.clear();
    }

    @Test
    void defaultsAreTheDocumentedPortsAndFile() {
        // The launchers, tray and a second launch read kavach.port; 12 ports 8080..8190 step 10, then OS (0).
        assertThat(PortSelector.CANDIDATES).containsExactly(
                8080, 8090, 8100, 8110, 8120, 8130, 8140, 8150, 8160, 8170, 8180, 8190);
        assertThat(PortSelector.candidatesWith("")).startsWith(8080).hasSize(12);
        assertThat(PortSelector.PORT_FILE).isEqualTo("kavach.port");
    }

    @Test
    void picksFirstCandidateWhenFree() {
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);

        selector.customize(factory);

        verify(factory).setPort(ports[0]);
        verify(factory).setAddress(InetAddress.getLoopbackAddress());
        selector.onWebServerInitialized(boundTo(ports[0]));
        assertThat(portFile).hasContent("http://127.0.0.1:" + ports[0]);
    }

    @Test
    void skipsOccupiedPortAndPicksNext() throws IOException {
        held.add(occupyLoopback(ports[0]));

        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
        selector.customize(factory);

        verify(factory).setPort(ports[1]);
        selector.onWebServerInitialized(boundTo(ports[1]));
        assertThat(portFile).hasContent("http://127.0.0.1:" + ports[1]);
    }

    @Test
    void fallsBackToOsPortWhenAllCandidatesTaken() throws IOException {
        for (int port : ports) {
            held.add(occupyLoopback(port));
        }

        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
        selector.customize(factory);

        verify(factory).setPort(0);
        assertThat(portFile).doesNotExist(); // nothing is known until the server has bound

        selector.onWebServerInitialized(boundTo(54321));
        assertThat(portFile).hasContent("http://127.0.0.1:54321");
    }

    @Test
    void preferredPortIsTriedFirst() {
        PortSelector preferring = new PortSelector(PortSelector.candidatesWith(String.valueOf(ports[2])), portFile);
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);

        preferring.customize(factory);

        verify(factory).setPort(ports[2]);
    }

    @Test
    void takenPreferredPortFallsThroughToTheNextCandidate() throws IOException {
        held.add(occupyLoopback(ports[2]));
        int[] candidates = PortSelector.candidatesWith(String.valueOf(ports[2]));
        assertThat(candidates[0]).isEqualTo(ports[2]);
        // Test-only list: the preferred port, then two known-free ports (never the real 8080 range).
        PortSelector preferring = new PortSelector(new int[]{candidates[0], ports[0], ports[1]}, portFile);
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);

        preferring.customize(factory);

        verify(factory).setPort(ports[0]);
    }

    @Test
    void candidateListHasPreferredFirstThenDefaultsWithoutDuplicates() {
        assertThat(PortSelector.candidatesWith("9000")).hasSize(13).startsWith(9000, 8080, 8090);
        assertThat(PortSelector.candidatesWith("8100")).hasSize(12).startsWith(8100, 8080, 8090, 8110);
        assertThat(PortSelector.candidatesWith(null)).isEqualTo(PortSelector.CANDIDATES);
        assertThat(PortSelector.candidatesWith(" ")).isEqualTo(PortSelector.CANDIDATES);
        assertThat(PortSelector.candidatesWith("abc")).isEqualTo(PortSelector.CANDIDATES);
        assertThat(PortSelector.candidatesWith("70000")).isEqualTo(PortSelector.CANDIDATES);
    }

    @Test
    void portFileLivesInTheDataDirectory() {
        assertThat(PortSelector.portFileIn(tmp)).isEqualTo(tmp.resolve("kavach.port"));
    }

    @Test
    void createsMissingDataDirectoryForThePortFile() {
        Path nested = tmp.resolve("not-yet").resolve("kavach.port");
        PortSelector nestedSelector = new PortSelector(ports, nested);

        nestedSelector.customize(mock(ConfigurableWebServerFactory.class));
        nestedSelector.onWebServerInitialized(boundTo(ports[0]));

        assertThat(nested).hasContent("http://127.0.0.1:" + ports[0]);
    }

    private static WebServerInitializedEvent boundTo(int port) {
        WebServer server = mock(WebServer.class);
        when(server.getPort()).thenReturn(port);
        WebServerInitializedEvent event = mock(WebServerInitializedEvent.class);
        when(event.getWebServer()).thenReturn(server);
        return event;
    }

    private static ServerSocket occupyLoopback(int port) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(false);
        s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        return s;
    }
}
