package com.misfinanzas.expensetracker.extraction;

import java.util.Optional;

/**
 * Identifies the image formats the extractors accept (JPEG, PNG, GIF, WebP)
 * from their magic bytes, so the declared {@code Content-Type} of an upload,
 * which the client controls, is never trusted on its own. Anything else
 * (PDF, HTML, SVG, other RIFF containers) is rejected.
 */
public final class MediaTypeSniffer {

    private static final int HEADER_BYTES = 12;

    private MediaTypeSniffer() {
    }

    /** The media type the leading bytes identify, or empty when they match no accepted format. */
    public static Optional<String> sniff(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return Optional.empty();
        }
        if (startsWith(bytes, 0xFF, 0xD8, 0xFF)) {
            return Optional.of("image/jpeg");
        }
        if (bytes.length >= 8 && startsWith(bytes, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return Optional.of("image/png");
        }
        if (bytes.length >= 6 && (startsWith(bytes, 'G', 'I', 'F', '8', '7', 'a')
                || startsWith(bytes, 'G', 'I', 'F', '8', '9', 'a'))) {
            return Optional.of("image/gif");
        }
        if (bytes.length >= HEADER_BYTES && startsWith(bytes, 'R', 'I', 'F', 'F')
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return Optional.of("image/webp");
        }
        return Optional.empty();
    }

    /**
     * The sniffed media type, but only when the client's declared type names
     * the same format; empty for unknown bytes, a missing type or a mismatch.
     */
    public static Optional<String> verified(byte[] bytes, String declaredContentType) {
        String declared = ReceiptExtractor.normalizeMediaType(declaredContentType);
        return sniff(bytes).filter(sniffed -> sniffed.equals(declared));
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
