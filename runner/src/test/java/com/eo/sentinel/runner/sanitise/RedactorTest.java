package com.eo.sentinel.runner.sanitise;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RedactorTest {

    @Test
    void masksEachKindOfSensitiveValueAndCountsThem() {
        Redactor r = new Redactor();

        String out = r.redact("mail a.b@example.com from 203.0.113.7 phone 9876543210 id 123456789012");

        assertThat(out).isEqualTo("mail <EMAIL> from <IP> phone <PHONE> id <ID_NUMBER>");
        assertThat(r.counts()).containsEntry("EMAIL", 1).containsEntry("IP", 1).containsEntry("PHONE", 1)
                .containsEntry("ID_NUMBER", 1);
        assertThat(r.sensitiveDetected()).isFalse();
    }

    @Test
    void masksJwtsAndAuthorizationHeaders() {
        Redactor r = new Redactor();
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.c2lnbmF0dXJl";

        String out = r.redact("token was " + jwt + "\nAuthorization: Bearer abc.def.ghi\nCookie: JSESSIONID=xyz");

        assertThat(out).doesNotContain("eyJ").doesNotContain("abc.def.ghi").doesNotContain("JSESSIONID=xyz");
        assertThat(out).contains("<JWT>").contains("Authorization: <REDACTED>").contains("Cookie: <REDACTED>");
    }

    @Test
    void masksSecretAssignmentsAndFlagsThem() {
        Redactor r = new Redactor();

        String out = r.redact("login failed password=hunter2 apiKey: \"k-123\" secret='abc' ok=1");

        assertThat(out).doesNotContain("hunter2").doesNotContain("k-123").doesNotContain("abc");
        assertThat(out).contains("ok=1");
        assertThat(r.sensitiveDetected()).isTrue();
    }

    @Test
    void masksPemBlocksAndFlagsThem() {
        Redactor r = new Redactor();

        String out = r.redact("key:\n-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg\n-----END PRIVATE KEY-----\nend");

        assertThat(out).isEqualTo("key:\n<PEM>\nend");
        assertThat(r.sensitiveDetected()).isTrue();
    }

    @Test
    void masksUserAndSessionIdAssignments() {
        Redactor r = new Redactor();

        assertThat(r.redact("userId=42 sessionId=abc123 user_id=7")).isEqualTo("userId=<ID> sessionId=<ID> user_id=<ID>");
    }

    @Test
    void leavesOrdinaryTextAndObjectHashesAlone() {
        Redactor r = new Redactor();
        String text = "Errors@1a2b3c4d binding failed; version 1.2.3; took 1234567 ms";

        assertThat(r.redact(text)).isEqualTo(text);
        assertThat(r.counts()).isEmpty();
    }

    @Test
    void doesNotTreatLongerNumbersAsPhones() {
        Redactor r = new Redactor();

        assertThat(r.redact("epoch 1732590330123 and 98765432101234")).contains("1732590330123").contains("98765432101234");
    }
}
