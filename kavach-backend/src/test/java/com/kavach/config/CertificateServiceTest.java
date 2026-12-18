package com.kavach.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CertificateServiceTest {

    @TempDir
    Path dir;

    private X509Certificate load(Path keystore, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, password.toCharArray());
        }
        return (X509Certificate) ks.getCertificate(CertificateService.KEY_ALIAS);
    }

    private List<String> names(X509Certificate cert) throws Exception {
        Collection<List<?>> sans = cert.getSubjectAlternativeNames();
        List<String> out = new ArrayList<>();
        if (sans != null) {
            for (List<?> san : sans) {
                out.add(String.valueOf(san.get(1)));
            }
        }
        return out;
    }

    @Test
    void lockedVariantCreatesTheCertificateOnceAndKeepsTheLockFile() throws IOException {
        Path first = CertificateService.ensureCertificateLocked(dir);
        byte[] bytes = Files.readAllBytes(first);

        Path second = CertificateService.ensureCertificateLocked(dir);

        assertThat(second).isEqualTo(first);
        assertThat(Files.readAllBytes(second)).isEqualTo(bytes);
        assertThat(dir.resolve(CertificateService.PASSWORD_FILENAME)).exists();
        assertThat(dir.resolve("tls.lock")).exists();
    }

    @Test
    void newCertificateNamesKavachLocalhostAndTheLoopbackAddresses() throws Exception {
        Path keystore = CertificateService.ensureCertificate(dir);

        X509Certificate cert = load(keystore, CertificateService.readPassword(dir));

        assertThat(cert.getSubjectX500Principal().getName()).contains("CN=kavach.localhost");
        assertThat(names(cert)).containsExactlyInAnyOrder("kavach.localhost", "localhost", "127.0.0.1",
                "0:0:0:0:0:0:0:1");
    }

    @Test
    void oldStyleCertificateIsRenewedKeepingThePasswordFile() throws Exception {
        Path keystore = dir.resolve(CertificateService.KEYSTORE_FILENAME);
        Path passwordFile = dir.resolve(CertificateService.PASSWORD_FILENAME);
        CertificateService.generate(keystore, "kavach-tls-123", false);
        Files.writeString(passwordFile, "kavach-tls-123");
        assertThat(names(load(keystore, "kavach-tls-123"))).isEmpty();

        Path result = CertificateService.ensureCertificate(dir);

        assertThat(result).isEqualTo(keystore);
        assertThat(Files.readString(passwordFile)).isEqualTo("kavach-tls-123");
        assertThat(names(load(keystore, "kavach-tls-123"))).contains("kavach.localhost", "localhost");
        assertThat(dir.resolve("kavach.p12.tmp")).doesNotExist();
    }

    @Test
    void unreadableKeystoreIsRegenerated() throws Exception {
        Path keystore = dir.resolve(CertificateService.KEYSTORE_FILENAME);
        Files.write(keystore, new byte[]{1, 2, 3, 4});
        Files.writeString(dir.resolve(CertificateService.PASSWORD_FILENAME), "kavach-tls-123");

        Path result = CertificateService.ensureCertificate(dir);

        assertThat(result).isEqualTo(keystore);
        X509Certificate cert = load(keystore, CertificateService.readPassword(dir));
        assertThat(names(cert)).contains("kavach.localhost");
    }
}
