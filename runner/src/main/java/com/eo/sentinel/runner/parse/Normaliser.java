package com.eo.sentinel.runner.parse;

import java.util.regex.Pattern;

/**
 * Collapses the variable parts of a message (ids, numbers, quoted values, object hashes) so that
 * the same defect produces the same text however often it recurs. Applied after redaction.
 */
public final class Normaliser {

    private static final Pattern UUID = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern OBJECT_HASH = Pattern.compile("@[0-9a-fA-F]{4,}");
    private static final Pattern HEX = Pattern.compile("\\b0x[0-9a-fA-F]+\\b");
    private static final Pattern QUOTED = Pattern.compile("'[^'\\n]{1,80}'|\"[^\"\\n]{1,80}\"");
    private static final Pattern NUMBER = Pattern.compile("\\b\\d+(?:[.,]\\d+)*\\b");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private static final int MAX_LENGTH = 300;

    private Normaliser() {
    }

    public static String normalise(String message) {
        if (message == null) {
            return "";
        }
        String s = UUID.matcher(message).replaceAll("<UUID>");
        s = OBJECT_HASH.matcher(s).replaceAll("@<H>");
        s = HEX.matcher(s).replaceAll("<HEX>");
        s = QUOTED.matcher(s).replaceAll("<STR>");
        s = NUMBER.matcher(s).replaceAll("<N>");
        s = SPACES.matcher(s).replaceAll(" ").trim();
        return s.length() > MAX_LENGTH ? s.substring(0, MAX_LENGTH) : s;
    }
}
