package com.eo.sentinel.runner.cli;

import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendClient.Assignment;
import com.eo.sentinel.runner.job.AnalysisService;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "analyze", description = "Run Claude Code headless (read-only tools) on collected jobs.",
        mixinStandardHelpOptions = true)
public class AnalyzeCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Parameters(arity = "0..*", paramLabel = "<jobId>", description = "Job ids to analyse.")
    List<UUID> jobIds = new ArrayList<>();

    @Option(names = "--all-ready", description = "Analyse every job that is waiting in READY_FOR_REVIEW.")
    boolean allReady;

    private final AnalysisService analysis;
    private final BackendClient backend;

    public AnalyzeCommand(AnalysisService analysis, BackendClient backend) {
        this.analysis = analysis;
        this.backend = backend;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        List<UUID> targets = new ArrayList<>(jobIds);
        if (allReady) {
            for (Assignment a : backend.jobsByStatus("READY_FOR_REVIEW")) {
                if (!targets.contains(a.id())) {
                    targets.add(a.id());
                }
            }
        }
        if (targets.isEmpty()) {
            out.println("Nothing to analyse. Give a job id or use --all-ready.");
            out.flush();
            return allReady ? 0 : 2;
        }
        int failures = 0;
        for (UUID id : targets) {
            out.println("Analysing job " + id + " ...");
            out.flush();
            AnalysisService.Outcome o = analysis.analyze(id);
            out.println((o.success() ? "  done: " : "  not done: ") + o.message());
            out.flush();
            if (!o.success()) {
                failures++;
            }
        }
        return failures == 0 ? 0 : 1;
    }
}
