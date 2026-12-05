package com.kavach.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Probes candidate ports at startup and picks the first available one.
 * Writes the chosen URL to kavach.port in the data directory
 * (kavach.data.dir) so the system tray, a second launch and the launcher scripts can open
 * the browser at the right address without hardcoding 8080. The file is deleted when the
 * JVM exits, acting as a presence signal: file exists = app is running at that URL.
 */
@Component
public class PortSelector implements WebServerFactoryCustomizer<ConfigurableWebServerFactory> {

    private static final Logger log = LoggerFactory.getLogger(PortSelector.class);
    static final int[] CANDIDATES = {8080, 8090, 8100};
    static final String PORT_FILE = "kavach.port";

    private final int[] candidates;
    private final Path portFile;

    @Autowired
    public PortSelector(@Value("${kavach.data.dir:${user.home}/.kavach}") String dataDir) {
        this(CANDIDATES, portFileIn(Path.of(dataDir)));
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
                writePortFile(port);
                log.info("Kavach bound to 127.0.0.1:{}", port);
                return;
            }
            log.warn("Port {} is already in use, trying next candidate", port);
        }
        // All candidates taken -- let the OS pick a free ephemeral port.
        factory.setPort(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        log.warn("All candidate ports taken; falling back to OS-assigned port");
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
