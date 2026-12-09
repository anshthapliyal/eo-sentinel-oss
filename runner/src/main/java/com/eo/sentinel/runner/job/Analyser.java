package com.eo.sentinel.runner.job;

import java.util.UUID;

/** What the daemon needs to analyse collected jobs on its own (implemented by {@link AnalysisService}). */
public interface Analyser {

    /** True when this machine holds the job's workspace (only the machine that collected a job can analyse it). */
    boolean hasWorkspace(UUID jobId);

    AnalysisService.Outcome analyze(UUID jobId);
}
