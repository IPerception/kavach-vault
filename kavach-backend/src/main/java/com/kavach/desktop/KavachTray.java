package com.kavach.desktop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.net.URL;

/** System tray icon with Open Kavach / Lock vault / Exit. Skipped quietly without a desktop. */
public class KavachTray {

    private static final Logger log = LoggerFactory.getLogger(KavachTray.class);
    private static final String ICON = "/tray-icon.png";

    private final Runnable open;
    private final Runnable lock;
    private final Runnable exit;
    private final String profile;
    private final Runnable switchProfile;
    private TrayIcon icon;

    /**
     * profile is null without profiles; switchProfile is null when this process cannot start
     * another one (the item is then left out).
     */
    public KavachTray(Runnable open, Runnable lock, Runnable exit, String profile, Runnable switchProfile) {
        this.open = open;
        this.lock = lock;
        this.exit = exit;
        this.profile = profile;
        this.switchProfile = switchProfile;
    }

    static String tooltip(String profile) {
        return profile == null || profile.isBlank() ? "Kavach" : "Kavach - " + profile;
    }

    /** True when the icon was added to the tray. Never throws. */
    public synchronized boolean install() {
        try {
            if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) {
                log.info("No system tray available; running without a tray icon");
                return false;
            }
            URL imageUrl = KavachTray.class.getResource(ICON);
            if (imageUrl == null) {
                log.info("Tray image {} not found; running without a tray icon", ICON);
                return false;
            }
            Image image = Toolkit.getDefaultToolkit().getImage(imageUrl);

            PopupMenu menu = new PopupMenu();
            menu.add(item("Open Kavach", open));
            menu.add(item("Lock vault", lock));
            if (switchProfile != null) {
                menu.add(item("Switch profile...", switchProfile));
            }
            menu.addSeparator();
            menu.add(item("Exit", exit));

            icon = new TrayIcon(image, tooltip(profile), menu);
            icon.setImageAutoSize(true);
            icon.addActionListener(e -> open.run());
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (Exception | LinkageError e) {
            log.info("Could not add the tray icon: {}", e.toString());
            icon = null;
            return false;
        }
    }

    public synchronized void remove() {
        if (icon != null) {
            try {
                SystemTray.getSystemTray().remove(icon);
            } catch (Exception | LinkageError e) {
                log.debug("Could not remove the tray icon: {}", e.toString());
            }
            icon = null;
        }
    }

    private static MenuItem item(String label, Runnable action) {
        MenuItem item = new MenuItem(label);
        item.addActionListener(e -> action.run());
        return item;
    }
}
