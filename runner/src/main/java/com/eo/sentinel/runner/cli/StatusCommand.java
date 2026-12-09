package com.eo.sentinel.runner.cli;

import com.eo.sentinel.runner.client.BackendHealthClient;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

@Command(name = "status", description = "Check that everything the runner needs is reachable.",
        mixinStandardHelpOptions = true)
public class StatusCommand implements Callable<Integer> {

    /** One named check; the action returns a short detail on success and throws on failure. */
    public record Check(String name, Callable<String> action) {
    }

    @Spec
    CommandSpec spec;

    private final BackendHealthClient backend;
    private final List<Check> checks;

    public StatusCommand(BackendHealthClient backend) {
        this(backend, List.of());
    }

    public StatusCommand(BackendHealthClient backend, List<Check> checks) {
        this.backend = backend;
        this.checks = checks;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        BackendHealthClient.HealthResult result = backend.check();
        out.println("Backend: " + (result.up() ? "UP" : "NOT REACHABLE") + " (" + result.detail() + ")");
        boolean allOk = result.up();
        for (Check check : checks) {
            try {
                out.println(check.name() + ": OK (" + check.action().call() + ")");
            } catch (Exception e) {
                allOk = false;
                out.println(check.name() + ": FAILED (" + e.getMessage() + ")");
            }
        }
        out.flush();
        return allOk ? 0 : 1;
    }
}
