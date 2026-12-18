package com.kavach.desktop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.awt.Desktop;
import java.net.URI;

/**
 * Opens a URL in the default browser. Never throws: a missing desktop (headless server, CI)
 * or a failed launch is logged and reported as false, so it cannot break start-up.
 */
@Component
public class BrowserOpener {

    private static final Logger log = LoggerFactory.getLogger(BrowserOpener.class);

    /** The actual desktop call, injectable so tests never open a browser. */
    @FunctionalInterface
    interface Launcher {
        /** Returns false when the platform has no way to browse. */
        boolean browse(URI uri) throws Exception;
    }

    private final boolean enabled;
    private final Launcher launcher;

    @Autowired
    public BrowserOpener(@Value("${kavach.open-browser:true}") boolean enabled) {
        this(enabled, BrowserOpener::browseWithDesktop);
    }

    BrowserOpener(boolean enabled, Launcher launcher) {
        this.enabled = enabled;
        this.launcher = launcher;
    }

    /**
     * The address shown to the user: kavach.localhost instead of 127.0.0.1. Browsers resolve
     * *.localhost to the loopback address themselves, and the certificate carries the name
     * (it also lists localhost, 127.0.0.1 and ::1). kavach.port keeps 127.0.0.1 for scripts
     * and Node, which may not resolve *.localhost.
     */
    static String forBrowser(String url) {
        return url.replaceFirst("^(https?://)127\\.0\\.0\\.1([:/]|$)", "$1kavach.localhost$2");
    }

    /** True when the browser was asked to open url (shown with kavach.localhost as the host). */
    public boolean open(String address) {
        String url = forBrowser(address);
        if (!enabled) {
            log.debug("kavach.open-browser=false; not opening {}", url);
            return false;
        }
        try {
            if (!launcher.browse(URI.create(url))) {
                log.info("No desktop browser available; open {} by hand", url);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.info("Could not open the browser ({}); open {} by hand", e.toString(), url);
            return false;
        }
    }

    private static boolean browseWithDesktop(URI uri) throws Exception {
        if (!Desktop.isDesktopSupported()) {
            return false;
        }
        Desktop desktop = Desktop.getDesktop();
        if (!desktop.isSupported(Desktop.Action.BROWSE)) {
            return false;
        }
        desktop.browse(uri);
        return true;
    }
}
