package com.kavach.document;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentTypeTest {

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void sniffsPdf() {
        assertThat(DocumentType.sniff(ascii("%PDF-1.7\n..."))).contains(DocumentType.PDF);
    }

    @Test
    void sniffsPng() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
        assertThat(DocumentType.sniff(png)).contains(DocumentType.PNG);
    }

    @Test
    void sniffsJpeg() {
        assertThat(DocumentType.sniff(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})).contains(DocumentType.JPEG);
    }

    @Test
    void sniffsGifBothVersions() {
        assertThat(DocumentType.sniff(ascii("GIF87a...."))).contains(DocumentType.GIF);
        assertThat(DocumentType.sniff(ascii("GIF89a...."))).contains(DocumentType.GIF);
    }

    @Test
    void sniffsWebpOnlyWithBothRiffAndWebpMarkers() {
        assertThat(DocumentType.sniff(ascii("RIFF\0\0\0\0WEBPVP8 "))).contains(DocumentType.WEBP);
        // A WAV file is RIFF too.
        assertThat(DocumentType.sniff(ascii("RIFF\0\0\0\0WAVEfmt "))).isEmpty();
    }

    @Test
    void rejectsSvgHtmlTextAndExecutables() {
        assertThat(DocumentType.sniff(ascii("<svg xmlns=\"http://www.w3.org/2000/svg\"/>"))).isEmpty();
        assertThat(DocumentType.sniff(ascii("<html><script>alert(1)</script>"))).isEmpty();
        assertThat(DocumentType.sniff(ascii("plain text"))).isEmpty();
        assertThat(DocumentType.sniff(ascii("MZ\u0090\0\u0003"))).isEmpty();
    }

    @Test
    void signatureMustStartAtOffsetZero() {
        assertThat(DocumentType.sniff(ascii("  %PDF-1.7"))).isEmpty();
    }

    @Test
    void shortOrNullInputIsNotAType() {
        assertThat(DocumentType.sniff(new byte[0])).isEmpty();
        assertThat(DocumentType.sniff(ascii("%PDF"))).isEmpty();
        assertThat(DocumentType.sniff(new byte[]{(byte) 0xFF, (byte) 0xD8})).isEmpty();
        assertThat(DocumentType.sniff(null)).isEmpty();
    }

    @Test
    void mimeTypeAndExtensionRoundTrip() {
        for (DocumentType type : DocumentType.values()) {
            assertThat(DocumentType.fromMimeType(type.mimeType())).contains(type);
            assertThat(type.extension()).matches("[a-z]+");
        }
        assertThat(DocumentType.fromMimeType("image/svg+xml")).isEqualTo(Optional.empty());
    }
}
