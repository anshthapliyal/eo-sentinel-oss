package com.eo.sentinel.runner.cli;

import com.eo.sentinel.runner.config.RunnerProperties;
import com.eo.sentinel.runner.job.Daemon;
import java.io.PrintWriter;
import java.time.Duration;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * The one command the daily schedule runs: wake the backend, start today's investigation, collect, analyse,
 * exit. An unfinished attempt (backend or Grafana unreachable, analysis not done) is retried by the command
 * itself, {@code runner.daily.retry-minutes} apart, up to {@code runner.daily.attempts} times: Task Scheduler
 * does not restart a task that exits non-zero. Exit code 0 when today's job is finished (COMPLETED, or
 * CANCELLED on the dashboard), 1 otherwise.
 */
@Command(name = "daily", mixinStandardHelpOptions = true,
        description = "Start today's investigation (or continue it), collect the logs, analyse with Claude Code, "
                + "then exit. Wakes the backend first and retries an unfinished run on its own. Run by the daily "
                + "scheduled task; safe to run again the same day.")
public class DailyCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Option(names = "--environment", defaultValue = "UAT", description = "Environment code (default: ${DEFAULT-VALUE}).")
    String environment;

    @Option(names = "--attempts", description = "Attempts before giving up for today (default: runner.daily.attempts).")
    Integer attempts;

    private final Daemon daemon;
    private final RunnerProperties.Daily cfg;

    public DailyCommand(Daemon daemon, RunnerProperties.Daily cfg) {
        this.daemon = daemon;
        this.cfg = cfg;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        try {
            String status = daemon.daily(environment, Math.max(1, attempts == null ? cfg.attempts() : attempts),
                    Duration.ofMinutes(cfg.retryMinutes()), line -> {
                        out.println(line);
                        out.flush();
                    });
            return Daemon.DONE.contains(status) ? 0 : 1;
        } catch (RuntimeException e) {
            out.println("Stopped: " + e.getMessage());
            out.flush();
            return 1;
        }
    }
}
