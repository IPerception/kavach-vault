package com.kavach.desktop;

import com.kavach.auth.AuthService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Once the server is listening: opens the browser and adds the tray icon. Both are skipped
 * when kavach.open-browser=false (tests, the Playwright harness) and when there is no
 * desktop. Without a web server (MockMvc tests) no event arrives and nothing happens.
 */
@Component
public class DesktopIntegration {

    private static final Logger log = LoggerFactory.getLogger(DesktopIntegration.class);

    private final BrowserOpener browser;
    private final AuthService authService;
    private final ConfigurableApplicationContext context;
    private final Environment env;
    private final boolean enabled;

    private volatile String url;
    private volatile KavachTray tray;

    public DesktopIntegration(BrowserOpener browser, AuthService authService,
                              ConfigurableApplicationContext context, Environment env,
                              @Value("${kavach.open-browser:true}") boolean enabled) {
        this.browser = browser;
        this.authService = authService;
        this.context = context;
        this.env = env;
        this.enabled = enabled;
    }

    @EventListener
    void onWebServerInitialized(WebServerInitializedEvent event) {
        // Decide the URL now: SslPropertyCleaner clears server.ssl.enabled on
        // ApplicationReadyEvent, so reading it later (in onReady, or when the tray's
        // "Open Kavach" is clicked) would give http:// for an HTTPS-only server.
        boolean ssl = env.getProperty("server.ssl.enabled", Boolean.class, false);
        url = (ssl ? "https" : "http") + "://127.0.0.1:" + event.getWebServer().getPort();
    }

    /** The URL the browser and tray open, fixed when the web server started; null before. */
    String url() {
        return url;
    }

    @EventListener
    void onReady(ApplicationReadyEvent event) {
        String target = url;
        if (!enabled || target == null) {
            return;
        }
        try {
            browser.open(target);
            KavachTray t = new KavachTray(
                    () -> browser.open(target),
                    () -> authService.logout("tray"),
                    this::exit);
            if (t.install()) {
                tray = t;
            }
        } catch (RuntimeException e) {
            log.info("Desktop integration skipped: {}", e.toString());
        }
    }

    @PreDestroy
    void removeTray() {
        KavachTray t = tray;
        if (t != null) {
            t.remove();
        }
    }


    /** Closes the context (so @PreDestroy zeroes the key) on its own thread, then exits. */
    private void exit() {
        Thread t = new Thread(() -> System.exit(SpringApplication.exit(context)), "kavach-exit");
        t.setDaemon(false);
        t.start();
    }
}
