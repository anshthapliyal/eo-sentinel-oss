package com.eo.sentinel.runner.cli;

import com.eo.sentinel.runner.job.AnalysisService;
import java.io.PrintWriter;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "submit", description = "Validate and submit an investigation-result.json written by Claude "
        + "in an interactive session in the job's workspace.", mixinStandardHelpOptions = true)
public class SubmitCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Parameters(index = "0", paramLabel = "<jobId>", description = "The job whose workspace holds the result.")
    UUID jobId;

    private final AnalysisService analysis;

    public SubmitCommand(AnalysisService analysis) {
        this.analysis = analysis;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        AnalysisService.Outcome o = analysis.submit(jobId);
        out.println((o.success() ? "Submitted: " : "Not submitted: ") + o.message());
        out.flush();
        return o.success() ? 0 : 1;
    }
}
