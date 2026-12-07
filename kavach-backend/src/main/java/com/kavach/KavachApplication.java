package com.kavach;

import com.kavach.config.CertificateService;
import com.kavach.desktop.BrowserOpener;
import com.kavach.desktop.InstanceLock;
import com.kavach.desktop.ProfilePicker;
import com.kavach.desktop.ProfileSelection;
import com.kavach.desktop.SecondLaunch;
import com.kavach.desktop.StartupFailureLog;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

@SpringBootApplication
public class KavachApplication {

    /*
     * Kavach's only outbound calls are the breach check and the update check.
     * Liquibase OSS >= 4.30 sends anonymous
     * usage analytics on every migration run by default, and neither Liquibase
     * nor Spring Boot offers an application property to turn that off (see
     * spring-projects/spring-boot#43067), so it is disabled via the system
     * property Liquibase reads at use time.
     *
     * A static block rather than a line in main(): @SpringBootTest contexts load
     * this class without calling main(), and they run Liquibase too.
     */
    static {
        System.setProperty("liquibase.analytics.enabled", "false");
    }

    // Held for the life of the process; a field so the lock is never garbage-collected.
    private static InstanceLock instanceLock;

    public static void main(String[] args) throws Exception {
        // Which vault this process runs (profiles, see ProfileSelection). An explicit
        // kavach.data.dir (tests, the e2e harness, dev) keeps the old behaviour: no profile.
        Path root = Paths.get(System.getProperty("user.home"), ".kavach");
        boolean openBrowser = Boolean.parseBoolean(System.getProperty("kavach.open-browser", "true"));
        boolean interactive = openBrowser && !GraphicsEnvironment.isHeadless();
        ProfileSelection.Result selection = ProfileSelection.resolve(args, root,
                System.getProperty("kavach.data.dir"), interactive, ProfilePicker::choose);
        if (selection instanceof ProfileSelection.Cancelled) {
            System.exit(0);
            return;
        }
        if (selection instanceof ProfileSelection.Failed failed) {
            StartupFailureLog.append(root.resolve("logs").resolve("kavach.log"),
                    new IllegalStateException(failed.message()));
            System.err.println(failed.message());
            if (interactive) {
                ProfilePicker.showError(failed.message());
            }
            System.exit(1);
            return;
        }
        ProfileSelection.Selected selected = (ProfileSelection.Selected) selection;
        args = selected.remainingArgs();
        Path certDir = selected.certDir();
        if (selected.name() != null) {
            System.setProperty("kavach.profile", selected.name());
            if (selected.preferredPort() != null) {
                System.setProperty("kavach.preferred-port", String.valueOf(selected.preferredPort()));
            } else {
                System.clearProperty("kavach.preferred-port");
            }
        }
        String dataDir = selected.dataDir().toString();
        System.setProperty("kavach.data.dir", dataDir);
        System.setProperty("spring.datasource.url", "jdbc:sqlite:" + dataDir + "/kavach.db");

        Path dataDirPath = selected.dataDir();
        // Kavach.exe has no console window, so the log goes to a file as well
        // (rolled by size and age, see application.properties). An explicit
        // logging.file.name still wins. Tests do not run main(), so they write no log file.
        Path logFile = dataDirPath.resolve("logs").resolve("kavach.log");
        if (System.getProperty("logging.file.name") == null) {
            System.setProperty("logging.file.name", logFile.toString());
        }

        SpringApplication app;
        try {
            Files.createDirectories(dataDirPath);

            // One Kavach per data directory: a second launch opens the browser at the running
            // instance and exits, before Spring (and a second server on the same database) starts.
            Optional<InstanceLock> lock = InstanceLock.tryAcquire(dataDirPath);
            if (lock.isEmpty()) {
                System.exit(SecondLaunch.run(dataDirPath, new BrowserOpener(openBrowser), System.out));
                return;
            }
            instanceLock = lock.get();

            // The certificate is shared by every profile, so it lives in the root, not the vault.
            Files.createDirectories(certDir);
            Path keystorePath = CertificateService.ensureCertificateLocked(certDir);
            if (keystorePath != null) {
                String ksPassword = CertificateService.readPassword(certDir);
                System.setProperty("server.ssl.enabled", "true");
                System.setProperty("server.ssl.key-store", "file:" + keystorePath);
                System.setProperty("server.ssl.key-store-password", ksPassword);
                System.setProperty("server.ssl.key-store-type", "PKCS12");
                System.setProperty("server.ssl.key-alias", CertificateService.KEY_ALIAS);
            }

            app = new SpringApplication(KavachApplication.class);
            // Spring defaults java.awt.headless to true, which disables the tray and browser
            // launch. Turn it off only when this machine has a desktop (false on servers and CI).
            if (!GraphicsEnvironment.isHeadless()) {
                app.setHeadless(false);
            }
        } catch (Throwable t) {
            // Logging is not set up until Spring starts, so record failures before that
            // ourselves; otherwise a Kavach.exe that fails early leaves no trace anywhere.
            StartupFailureLog.append(logFile, t);
            throw t;
        }
        app.run(args);
    }
}
