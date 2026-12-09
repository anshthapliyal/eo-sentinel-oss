package com.eo.sentinel.incident;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FingerprintTest {

    private static String fp(String env, String level, String ex, String logger, String msg, String frame) {
        return Fingerprint.compute(env, level, ex, logger, msg, frame);
    }

    @Test
    void isStableAndHex() {
        String a = fp("UAT", "ERROR", "java.lang.NullPointerException", "x.Y", "boom <N>", "Svc.run");
        assertThat(a).isEqualTo(fp("UAT", "ERROR", "java.lang.NullPointerException", "x.Y", "boom <N>", "Svc.run"));
        assertThat(a).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    void levelIsCaseInsensitive() {
        assertThat(fp("UAT", "error", null, "x.Y", "m", "f")).isEqualTo(fp("UAT", "ERROR", null, "x.Y", "m", "f"));
    }

    @Test
    void anyIdentityFieldChangesTheHash() {
        String base = fp("UAT", "ERROR", "E", "x.Y", "m", "f");
        assertThat(fp("DEV", "ERROR", "E", "x.Y", "m", "f")).isNotEqualTo(base);
        assertThat(fp("UAT", "WARN", "E", "x.Y", "m", "f")).isNotEqualTo(base);
        assertThat(fp("UAT", "ERROR", "F", "x.Y", "m", "f")).isNotEqualTo(base);
        assertThat(fp("UAT", "ERROR", "E", "x.Y", "n", "f")).isNotEqualTo(base);
        assertThat(fp("UAT", "ERROR", "E", "x.Y", "m", "g")).isNotEqualTo(base);
    }

    @Test
    void loggerOnlyMattersWhenThereIsNoException() {
        assertThat(fp("UAT", "ERROR", "E", "x.Y", "m", "f")).isEqualTo(fp("UAT", "ERROR", "E", "other.Z", "m", "f"));
        assertThat(fp("UAT", "WARN", null, "x.Y", "m", "f")).isNotEqualTo(fp("UAT", "WARN", null, "other.Z", "m", "f"));
    }
}
