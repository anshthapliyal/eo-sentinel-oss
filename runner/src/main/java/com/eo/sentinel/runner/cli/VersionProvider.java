package com.eo.sentinel.runner.cli;

import picocli.CommandLine.IVersionProvider;

public class VersionProvider implements IVersionProvider {

    @Override
    public String[] getVersion() {
        String version = VersionProvider.class.getPackage().getImplementationVersion();
        return new String[] {"eo-runner " + (version == null ? "dev" : version)};
    }
}
