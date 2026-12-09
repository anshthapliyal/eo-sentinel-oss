package com.eo.sentinel.job;

import com.eo.sentinel.common.Db;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/environments")
@PreAuthorize("hasAnyRole('ADMIN','VIEWER')")
public class EnvironmentController {

    /** {@code lastCollectedUntil} is the end of the newest window that was collected successfully. */
    public record EnvironmentView(String code, String displayName, boolean enabled, int maxWindowHours,
            Instant lastCollectedUntil) {
    }

    private final JdbcClient jdbc;

    public EnvironmentController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    public List<EnvironmentView> list() {
        return jdbc.sql("""
                select e.code, e.display_name, e.enabled, e.max_window_hours,
                       (select max(j.window_end) from investigation_jobs j
                        where j.environment_id = e.id
                          and j.status in ('READY_FOR_REVIEW', 'ANALYSING', 'COMPLETED')) as last_collected
                from environments e order by e.code
                """).query((rs, i) -> new EnvironmentView(rs.getString("code"), rs.getString("display_name"),
                rs.getBoolean("enabled"), rs.getInt("max_window_hours"), Db.instant(rs, "last_collected"))).list();
    }
}
