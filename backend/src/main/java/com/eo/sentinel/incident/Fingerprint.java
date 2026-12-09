package com.eo.sentinel.incident;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Incident identity: sha256 of environment, level, root exception type (or logger when there is no
 * exception), the normalised message and the first application frame. The runner supplies the
 * normalised fields; the hash and its version live here so they can change in one place.
 */
public final class Fingerprint {

    public static final int VERSION = 1;

    private Fingerprint() {
    }

    public static String compute(String environment, String level, String exceptionType, String logger,
            String normalisedMessage, String appFrame) {
        String root = exceptionType != null && !exceptionType.isBlank() ? exceptionType : nullToEmpty(logger);
        String canonical = String.join("|", "v" + VERSION, environment, nullToEmpty(level).toUpperCase(), root,
                nullToEmpty(normalisedMessage), nullToEmpty(appFrame));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
