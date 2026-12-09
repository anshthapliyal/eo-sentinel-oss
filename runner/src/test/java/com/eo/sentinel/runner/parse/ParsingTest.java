package com.eo.sentinel.runner.parse;

import static org.assertj.core.api.Assertions.assertThat;

import com.eo.sentinel.runner.Fixtures;
import com.eo.sentinel.runner.client.LokiClient.LogLine;
import com.eo.sentinel.runner.parse.LogParser.ParseResult;
import com.eo.sentinel.runner.parse.StackAnalyzer.StackInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

class ParsingTest {

    private final LogParser parser = new LogParser();
    private final StackAnalyzer analyzer = new StackAnalyzer("com.example.shop");

    @Test
    void stitchesStackTraceLinesOntoTheirHeader() {
        ParseResult r = parser.parse(Fixtures.lines(Fixtures.npeRequest("t1", 7)));

        assertThat(r.linesRead()).isEqualTo(10);
        assertThat(r.events()).hasSize(4);
        LogEvent error = r.events().get(3);
        assertThat(error.level()).isEqualTo("ERROR");
        assertThat(error.logger()).isEqualTo("com.example.shop.common.advice.ApplicationExceptionHandler");
        assertThat(error.traceId()).isEqualTo("t1");
        assertThat(error.message()).isEqualTo("[handleRunTimeException] Exception Occurred");
        assertThat(error.continuation()).hasSize(6);
        assertThat(r.stitchingFailures()).isZero();
    }

    @Test
    void neverKeepsUserOrSessionIds() {
        ParseResult r = parser.parse(Fixtures.lines(Fixtures.npeRequest("t1", 7)));

        assertThat(r.events()).allSatisfy(e -> assertThat(e.render()).doesNotContain("userId").doesNotContain("42"));
    }

    @Test
    void countsContinuationLinesThatHaveNoHeader() {
        List<LogLine> lines = Fixtures.lines("\tat com.example.shop.service.X.y(X.java:1)",
                Fixtures.header("WARN", "com.example.shop.A", "", "hello"), "\tat com.example.shop.service.X.y(X.java:2)");

        ParseResult r = parser.parse(lines);

        assertThat(r.stitchingFailures()).isEqualTo(1);
        assertThat(r.events()).hasSize(1);
        assertThat(r.events().get(0).continuation()).hasSize(1);
        assertThat(r.events().get(0).traceId()).isEmpty();
    }

    @Test
    void keepsStreamsSeparate() {
        LogLine a = new LogLine("s=a", 1_000_000L, Fixtures.header("ERROR", "com.example.shop.A", "ta", "from a"));
        LogLine b = new LogLine("s=b", 2_000_000L, Fixtures.header("ERROR", "com.example.shop.B", "tb", "from b"));
        LogLine aTrace = new LogLine("s=a", 3_000_000L, "\tat com.example.shop.A.run(A.java:5)");

        ParseResult r = parser.parse(List.of(a, b, aTrace));

        assertThat(r.events().get(0).continuation()).hasSize(1);
        assertThat(r.events().get(1).continuation()).isEmpty();
    }

    @Test
    void findsRootCauseAndFirstApplicationFrameSkippingProxies() {
        ParseResult r = parser.parse(Fixtures.lines(Fixtures.concat(
                new String[] {Fixtures.header("ERROR", "com.example.shop.X", "t9", "failed"),
                    "org.springframework.web.util.NestedServletException: Request processing failed",
                    "\tat org.springframework.web.servlet.FrameworkServlet.processRequest(FrameworkServlet.java:1)",
                    "Caused by: java.sql.SQLException: connection 17 refused",
                    "\tat com.example.shop.service.OrderService$$SpringCGLIB$$0.load(<generated>)",
                    "\tat com.example.shop.repository.OrderRepo.load(OrderRepo.java:44)",
                    "\t... 12 common frames omitted"})));

        StackInfo info = analyzer.analyze(r.events().get(0));

        assertThat(info.rootExceptionType()).isEqualTo("java.sql.SQLException");
        assertThat(info.rootMessage()).isEqualTo("connection 17 refused");
        assertThat(info.firstAppFrame()).isEqualTo("OrderRepo.load");
        assertThat(info.exceptionChain()).containsExactly(
                "org.springframework.web.util.NestedServletException", "java.sql.SQLException");
    }

    @Test
    void recordsWithoutAnExceptionHaveNoRoot() {
        ParseResult r = parser.parse(Fixtures.lines(
                Fixtures.header("WARN", "com.example.shop.job.Sync", "", "Product 12 has no price")));

        StackInfo info = analyzer.analyze(r.events().get(0));

        assertThat(info.hasException()).isFalse();
        assertThat(info.firstAppFrame()).isNull();
    }

    @Test
    void summariseKeepsApplicationFramesAndTheEdges() {
        List<String> frames = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            frames.add("org.framework.Thing.m" + i + "(Thing.java:" + i + ")");
        }
        frames.add(50, "com.example.shop.service.A.run(A.java:1)");

        List<String> kept = analyzer.summarise(frames, 30);

        assertThat(kept).hasSizeLessThanOrEqualTo(30);
        assertThat(kept).contains("com.example.shop.service.A.run(A.java:1)");
        assertThat(kept.get(0)).isEqualTo(frames.get(0));
        assertThat(kept.get(kept.size() - 1)).isEqualTo(frames.get(frames.size() - 1));
    }

    @Test
    void normaliserCollapsesVariableParts() {
        assertThat(Normaliser.normalise("Product 12 has no price")).isEqualTo("Product <N> has no price");
        assertThat(Normaliser.normalise("Not found: 'Intro to Java' id=3f2b8c1e-1111-2222-3333-444455556666"))
                .isEqualTo("Not found: <STR> id=<UUID>");
        assertThat(Normaliser.normalise("Errors@1a2b3c4d binding failed at 0xFF")).isEqualTo("Errors@<H> binding failed at <HEX>");
        assertThat(Normaliser.normalise("x".repeat(500))).hasSize(300);
        assertThat(Normaliser.normalise(null)).isEmpty();
    }
}
