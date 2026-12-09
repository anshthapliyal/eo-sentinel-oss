package com.eo.sentinel.runner.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.eo.sentinel.runner.client.BackendHealthClient;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class StatusCommandTest {

    private static BackendHealthClient stub(boolean up) {
        return new BackendHealthClient("http://localhost:1", Duration.ofMillis(100)) {
            @Override
            public HealthResult check() {
                return new HealthResult(up, up ? "HTTP 200" : "connection refused");
            }
        };
    }

    private static int run(boolean backendUp, StringWriter out) {
        CommandLine cli = new CommandLine(new RunnerCommand());
        cli.addSubcommand(new StatusCommand(stub(backendUp)));
        cli.setOut(new PrintWriter(out));
        return cli.execute("status");
    }

    @Test
    void exitsZeroAndSaysUpWhenBackendIsUp() {
        StringWriter out = new StringWriter();

        assertThat(run(true, out)).isZero();
        assertThat(out.toString()).contains("Backend: UP");
    }

    @Test
    void exitsNonZeroWhenBackendIsNotReachable() {
        StringWriter out = new StringWriter();

        assertThat(run(false, out)).isEqualTo(1);
        assertThat(out.toString()).contains("NOT REACHABLE").contains("connection refused");
    }
}
