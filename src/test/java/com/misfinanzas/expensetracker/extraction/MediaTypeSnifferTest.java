package com.misfinanzas.expensetracker.extraction;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MediaTypeSnifferTest {

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void detectsJpeg() {
        assertThat(MediaTypeSniffer.sniff(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10))).contains("image/jpeg");
    }

    @Test
    void detectsPng() {
        assertThat(MediaTypeSniffer.sniff(bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0))).contains("image/png");
    }

    @Test
    void detectsBothGifVersions() {
        assertThat(MediaTypeSniffer.sniff(ascii("GIF87a\u0001\u0000"))).contains("image/gif");
        assertThat(MediaTypeSniffer.sniff(ascii("GIF89a\u0001\u0000"))).contains("image/gif");
    }

    @Test
    void detectsWebp() {
        assertThat(MediaTypeSniffer.sniff(ascii("RIFF\u0010\u0000\u0000\u0000WEBPVP8 "))).contains("image/webp");
    }

    @Test
    void rejectsOtherRiffContainers() {
        assertThat(MediaTypeSniffer.sniff(ascii("RIFF\u0010\u0000\u0000\u0000WAVEfmt "))).isEmpty();
    }

    @Test
    void rejectsPdfHtmlAndSvg() {
        assertThat(MediaTypeSniffer.sniff(ascii("%PDF-1.7\n"))).isEqualTo(Optional.empty());
        assertThat(MediaTypeSniffer.sniff(ascii("<html><script>alert(1)</script>"))).isEmpty();
        assertThat(MediaTypeSniffer.sniff(ascii("<svg xmlns=\"http://www.w3.org/2000/svg\"/>"))).isEmpty();
    }

    @Test
    void rejectsEmptyTruncatedAndNullInput() {
        assertThat(MediaTypeSniffer.sniff(new byte[0])).isEmpty();
        assertThat(MediaTypeSniffer.sniff(bytes(0xFF, 0xD8))).isEmpty();
        assertThat(MediaTypeSniffer.sniff(null)).isEmpty();
    }

    @Test
    void matchesAClientTypeOnlyWhenItAgreesWithTheBytes() {
        byte[] png = bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0);

        assertThat(MediaTypeSniffer.verified(png, "image/png")).contains("image/png");
        assertThat(MediaTypeSniffer.verified(png, "IMAGE/PNG; charset=x")).contains("image/png");
        assertThat(MediaTypeSniffer.verified(png, "image/jpeg")).isEmpty();
        assertThat(MediaTypeSniffer.verified(png, "application/pdf")).isEmpty();
        assertThat(MediaTypeSniffer.verified(png, null)).isEmpty();
    }
}
