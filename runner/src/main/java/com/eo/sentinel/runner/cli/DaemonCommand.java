package com.eo.sentinel.runner.cli;

import com.eo.sentinel.runner.job.Daemon;
import java.io.PrintWriter;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "daemon", description = "Poll the backend for jobs and collect evidence for each one.",
        mixinStandardHelpOptions = true)
public class DaemonCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Option(names = "--once", description = "Process at most one job, then exit (useful for testing).")
    boolean once;

    private final Daemon daemon;

    public DaemonCommand(Daemon daemon) {
        this.daemon = daemon;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        AtomicBoolean stop = new AtomicBoolean();
        Thread hook = new Thread(() -> stop.set(true), "daemon-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            daemon.run(stop::get, line -> {
                out.println(line);
                out.flush();
            }, once);
            return 0;
        } catch (RuntimeException e) {
            out.println("Stopped: " + e.getMessage());
            return 1;
        } finally {
            if (!stop.get()) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException ignored) {
                    // already shutting down
                }
            }
        }
    }
}
