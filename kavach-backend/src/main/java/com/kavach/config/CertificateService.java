package com.kavach.config;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Date;
import java.util.List;

public class CertificateService {

    private static final Logger log = LoggerFactory.getLogger(CertificateService.class);
    public static final String KEYSTORE_FILENAME = "kavach.p12";
    public static final String PASSWORD_FILENAME = "tls.key";
    public static final String KEY_ALIAS = "kavach";
    public static final String LOCK_FILENAME = "tls.lock";
    /** The address Kavach opens in the browser; the certificate's CN and first DNS name. */
    static final String HOST_NAME = "kavach.localhost";

    private CertificateService() {}

    public static Path ensureCertificate(Path dataDir) {
        Path keystorePath = dataDir.resolve(KEYSTORE_FILENAME);
        Path passwordPath = dataDir.resolve(PASSWORD_FILENAME);

        if (Files.exists(keystorePath) && Files.exists(passwordPath)) {
            try {
                String password = readPassword(dataDir);
                if (hasName(keystorePath, password)) {
                    return keystorePath;
                }
                // Certificate from before the name was added: renew it, keeping tls.key as it is.
                log.info("Renewing the TLS certificate to add {} (browsers will warn once more)", HOST_NAME);
                Path tmp = dataDir.resolve(KEYSTORE_FILENAME + ".tmp");
                generate(tmp, password, true);
                Files.move(tmp, keystorePath, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                return keystorePath;
            } catch (Exception e) {
                log.warn("Existing TLS certificate could not be used ({}). Creating a new one.",
                        e.toString());
            }
        }

        log.info("Generating self-signed TLS certificate for {} HTTPS...", HOST_NAME);
        try {
            String password = "kavach-tls-" + System.currentTimeMillis();
            generate(keystorePath, password, true);
            Files.writeString(passwordPath, password);
            log.info("TLS certificate created at {}", keystorePath);
            return keystorePath;
        } catch (Exception e) {
            log.warn("TLS certificate generation failed ({}). Starting on HTTP instead.", e.getMessage());
            return null;
        }
    }

    /** True when the keystore's certificate lists kavach.localhost as a DNS name. */
    private static boolean hasName(Path keystorePath, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystorePath)) {
            ks.load(in, password.toCharArray());
        }
        if (!(ks.getCertificate(KEY_ALIAS) instanceof X509Certificate cert)) {
            return false;
        }
        Collection<List<?>> names = cert.getSubjectAlternativeNames();
        if (names == null) {
            return false;
        }
        for (List<?> entry : names) {
            if (Integer.valueOf(GeneralName.dNSName).equals(entry.get(0)) && HOST_NAME.equals(entry.get(1))) {
                return true;
            }
        }
        return false;
    }

    /**
     * ensureCertificate under an OS file lock (dir/tls.lock): the certificate is shared by every
     * profile, so two first launches must not write a mismatched kavach.p12 and tls.key.
     */
    public static Path ensureCertificateLocked(Path dataDir) throws IOException {
        try (FileChannel channel = FileChannel.open(dataDir.resolve(LOCK_FILENAME),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            return ensureCertificate(dataDir);
        }
    }

    public static String readPassword(Path dataDir) throws Exception {
        return Files.readString(dataDir.resolve(PASSWORD_FILENAME)).strip();
    }

    /**
     * Writes a self-signed keystore. withSan=false makes the older certificate (CN=localhost,
     * no subject alternative names); it exists for tests of the renewal path only.
     */
    static void generate(Path keystorePath, String password, boolean withSan) throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048, new SecureRandom());
        KeyPair keyPair = keyGen.generateKeyPair();

        X500Name subject = new X500Name(withSan ? "CN=" + HOST_NAME + ",O=Kavach" : "CN=localhost,O=Kavach");
        BigInteger serial = new BigInteger(64, new SecureRandom());
        Date notBefore = new Date();
        Date notAfter = new Date(notBefore.getTime() + 3650L * 24 * 60 * 60 * 1000);

        X509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
                subject, serial, notBefore, notAfter, subject, keyPair.getPublic());
        if (withSan) {
            certBuilder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName[]{
                    new GeneralName(GeneralName.dNSName, HOST_NAME),
                    new GeneralName(GeneralName.dNSName, "localhost"),
                    new GeneralName(GeneralName.iPAddress, "127.0.0.1"),
                    new GeneralName(GeneralName.iPAddress, "::1")}));
        }

        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                .build(keyPair.getPrivate());

        X509Certificate cert = new JcaX509CertificateConverter()
                .getCertificate(certBuilder.build(signer));

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(KEY_ALIAS, keyPair.getPrivate(), password.toCharArray(),
                new Certificate[]{cert});
        try (OutputStream out = Files.newOutputStream(keystorePath)) {
            ks.store(out, password.toCharArray());
        }
    }
}
