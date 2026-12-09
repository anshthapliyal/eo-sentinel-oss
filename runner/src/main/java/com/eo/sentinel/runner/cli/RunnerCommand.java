package com.eo.sentinel.runner.cli;

import picocli.CommandLine.Command;

/** Root command. Subcommands are registered by the application (daemon, analyze, submit, ... arrive in M1). */
@Command(name = "eo-runner", description = "EO Sentinel runner.", mixinStandardHelpOptions = true,
        versionProvider = VersionProvider.class)
public class RunnerCommand implements Runnable {

    @Override
    public void run() {
        // With no subcommand, picocli prints usage through the application (see RunnerApplication).
    }
}
