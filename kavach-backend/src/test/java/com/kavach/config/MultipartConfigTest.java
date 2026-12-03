package com.kavach.config;

import jakarta.servlet.MultipartConfigElement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class MultipartConfigTest {

    private static final long MB = 1024L * 1024L;

    @Autowired
    MultipartConfigElement multipart;

    @Test
    void limitsAreFiftyMegabytesPerFile() {
        assertThat(multipart.getMaxFileSize()).isEqualTo(50 * MB);
        assertThat(multipart.getMaxRequestSize()).isEqualTo(51 * MB);
    }

    @Test
    void spoolThresholdIsAboveTheMaxSoAcceptedUploadsNeverTouchDisk() {
        // Tomcat only writes a part to its temp directory when it exceeds the threshold.
        assertThat(multipart.getFileSizeThreshold()).isGreaterThanOrEqualTo((int) multipart.getMaxFileSize());
    }
}
