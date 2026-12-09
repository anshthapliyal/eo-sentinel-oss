package com.eo.sentinel.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Append-only record of security-relevant actions (who did what to what). */
@Component
public class AuditLog {

    private final JdbcClient jdbc;

    public AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String actor, String action, String target, String detail) {
        jdbc.sql("insert into audit_logs (actor, action, target, detail) values (?, ?, ?, ?)")
                .params(actor, action, target, detail == null ? null : truncate(detail, 1000))
                .update();
    }

    static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
