package com.kavach.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class CertificateServiceTest {

    @TempDir
    Path dir;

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
}
