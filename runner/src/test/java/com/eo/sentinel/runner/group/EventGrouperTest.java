package com.eo.sentinel.runner.group;

import static org.assertj.core.api.Assertions.assertThat;

import com.eo.sentinel.runner.Fixtures;
import com.eo.sentinel.runner.parse.LogParser;
import com.eo.sentinel.runner.parse.StackAnalyzer;
import com.eo.sentinel.runner.sanitise.Redactor;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EventGrouperTest {

    private List<IncidentGroup> group(String... lines) {
        var parsed = new LogParser().parse(Fixtures.lines(lines));
        return new EventGrouper(new StackAnalyzer("com.example.shop"), new Redactor()).group(parsed.events());
    }

    @Test
    void sameDefectWithDifferentIdsIsOneGroup() {
        List<IncidentGroup> groups = group(Fixtures.concat(Fixtures.npeRequest("t1", 7), Fixtures.npeRequest("t2", 8),
                Fixtures.npeRequest("t3", 9)));

        assertThat(groups).hasSize(1);
        IncidentGroup g = groups.get(0);
        assertThat(g.count()).isEqualTo(3);
        assertThat(g.level()).isEqualTo("ERROR");
        assertThat(g.exceptionType()).isEqualTo("java.lang.NullPointerException");
        assertThat(g.normalisedMessage()).isEqualTo("Cannot invoke <STR> because order <N> is null");
        assertThat(g.appFrame()).isEqualTo("OrderService.placeOrder");
    }

    @Test
    void rebuildsTheCallPathAndEndpointFromTheAspectLines() {
        IncidentGroup g = group(Fixtures.npeRequest("t1", 7)).get(0);

        IncidentGroup.Occurrence o = g.occurrences().get(0);
        assertThat(o.callPath()).containsExactly("OrderController.placeOrder", "OrderService.placeOrder [failed]");
        assertThat(g.endpoint()).isEqualTo("OrderController.placeOrder");
        assertThat(o.traceId()).isEqualTo("t1");
    }

    @Test
    void warnWithoutAnExceptionGroupsByLoggerAndMessage() {
        List<IncidentGroup> groups = group(
                Fixtures.header("WARN", "com.example.shop.job.Sync", "", "Product 12 has no price"),
                Fixtures.header("WARN", "com.example.shop.job.Sync", "", "Product 98 has no price"),
                Fixtures.header("INFO", "com.example.shop.job.Sync", "", "Sync finished"));

        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).level()).isEqualTo("WARN");
        assertThat(groups.get(0).count()).isEqualTo(2);
        assertThat(groups.get(0).exceptionType()).isNull();
        assertThat(groups.get(0).normalisedMessage()).isEqualTo("Product <N> has no price");
    }

    @Test
    void errorsComeFirstThenByCountAndEvidenceIdsAreSequential() {
        String[] warns = new String[5];
        for (int i = 0; i < warns.length; i++) {
            warns[i] = Fixtures.header("WARN", "com.example.shop.job.Sync", "", "Product " + i + " has no price");
        }
        List<IncidentGroup> groups = group(Fixtures.concat(warns, Fixtures.npeRequest("t1", 1)));

        assertThat(groups.get(0).level()).isEqualTo("ERROR");
        assertThat(groups.get(1).level()).isEqualTo("WARN");
        List<String> ids = groups.stream().flatMap(g -> g.occurrences().stream()).map(IncidentGroup.Occurrence::evidenceId)
                .toList();
        assertThat(ids).startsWith("L1", "L2");
        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void excerptsAreRedactedAndBounded() {
        String[] lines = Fixtures.concat(new String[] {
            Fixtures.header("ERROR", "com.example.shop.X", "t1", "Login failed for ravi@example.com password=hunter2"),
            "java.lang.IllegalStateException: boom"}, new String[0]);

        IncidentGroup g = group(lines).get(0);
        String excerpt = g.occurrences().get(0).excerpt();

        assertThat(excerpt).doesNotContain("ravi@example.com").doesNotContain("hunter2").contains("<EMAIL>");
        assertThat(excerpt.length()).isLessThanOrEqualTo(4096);
        assertThat(g.message()).doesNotContain("hunter2");
    }

    @Test
    void firstAndLastSeenSpanTheGroup() {
        IncidentGroup g = group(Fixtures.concat(Fixtures.npeRequest("t1", 7), Fixtures.npeRequest("t2", 8))).get(0);

        assertThat(g.firstSeen()).isBefore(g.lastSeen());
        assertThat(g.firstSeen()).isAfterOrEqualTo(Fixtures.BASE);
        assertThat(g.lastSeen()).isBefore(Instant.parse("2026-11-26T04:46:00Z"));
    }

    @Test
    void representativeSelectionIsBoundedAndSpread() {
        assertThat(EventGrouper.representativeIndexes(1)).containsExactly(0);
        assertThat(EventGrouper.representativeIndexes(2)).containsExactly(0, 1);
        assertThat(EventGrouper.representativeIndexes(1000)).hasSizeLessThanOrEqualTo(5).contains(0, 999);
    }
}
