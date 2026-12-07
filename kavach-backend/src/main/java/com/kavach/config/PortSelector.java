package com.kavach.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Probes candidate ports at startup and picks the first available one: the preferred port
 * (kavach.preferred-port, if set), then 8080, 8090 ... 8190, then an OS-assigned port.
 * Writes the URL of the port the server really bound to kavach.port in the data directory
 * (kavach.data.dir) so the system tray, a second launch and the launcher scripts can open
 * the browser at the right address without hardcoding 8080. The file is deleted when the
 * JVM exits, acting as a presence signal: file exists = app is running at that URL.
 */
@Component
public class PortSelector implements WebServerFactoryCustomizer<ConfigurableWebServerFactory> {

    private static final Logger log = LoggerFactory.getLogger(PortSelector.class);
    /** 12 ports, 8080 to 8190 in steps of 10, so that many profiles can run at once. */
    static final int[] CANDIDATES = {8080, 8090, 8100, 8110, 8120, 8130, 8140, 8150, 8160, 8170, 8180, 8190};
    static final String PORT_FILE = "kavach.port";

    private final int[] candidates;
    private final Path portFile;

    @Autowired
    public PortSelector(@Value("${kavach.data.dir:${user.home}/.kavach}") String dataDir,
                        @Value("${kavach.preferred-port:}") String preferredPort) {
        this(candidatesWith(preferredPort), portFileIn(Path.of(dataDir)));
    }

    /** The preferred port (when set and valid) first, then the defaults, without duplicates. */
    static int[] candidatesWith(String preferredPort) {
        Set<Integer> ordered = new LinkedHashSet<>();
        if (preferredPort != null && !preferredPort.isBlank()) {
            try {
                int port = Integer.parseInt(preferredPort.strip());
                if (port >= 1 && port <= 65535) {
                    ordered.add(port);
                } else {
                    log.warn("Ignoring kavach.preferred-port {}: out of range", preferredPort);
                }
            } catch (NumberFormatException e) {
                log.warn("Ignoring kavach.preferred-port {}: not a number", preferredPort);
            }
        }
        for (int port : CANDIDATES) {
            ordered.add(port);
        }
        return ordered.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Where the running instance's URL is published for the given data directory. */
    public static Path portFileIn(Path dataDir) {
        return dataDir.resolve(PORT_FILE);
    }

    /** For tests: probe these ports and write this file, so a running Kavach cannot interfere. */
    PortSelector(int[] candidates, Path portFile) {
        this.candidates = candidates.clone();
        this.portFile = portFile;
    }

    @Override
    public void customize(ConfigurableWebServerFactory factory) {
        for (int port : candidates) {
            if (isAvailable(port)) {
                factory.setPort(port);
                factory.setAddress(InetAddress.getLoopbackAddress());
                log.info("Kavach will bind to 127.0.0.1:{}", port);
                return;
            }
            log.warn("Port {} is already in use, trying next candidate", port);
        }
        // All candidates taken -- let the OS pick a free ephemeral port.
        factory.setPort(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        log.warn("All candidate ports taken; falling back to OS-assigned port");
    }

    /**
     * Publishes the port the server actually bound to, which is the only reliable source when
     * the OS picked it (port 0) or another process took the probed port in the meantime.
     */
    @EventListener
    public void onWebServerInitialized(WebServerInitializedEvent event) {
        writePortFile(event.getWebServer().getPort());
    }

    private boolean isAvailable(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void writePortFile(int port) {
        try {
            String scheme = "true".equals(System.getProperty("server.ssl.enabled")) ? "https" : "http";
            String url = scheme + "://127.0.0.1:" + port;
            Files.createDirectories(portFile.toAbsolutePath().getParent());
            Files.writeString(portFile, url,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            portFile.toFile().deleteOnExit();
            log.info("Kavach URL: {}", url);
        } catch (IOException e) {
            log.warn("Could not write {}: {}", portFile, e.getMessage());
        }
    }
}
