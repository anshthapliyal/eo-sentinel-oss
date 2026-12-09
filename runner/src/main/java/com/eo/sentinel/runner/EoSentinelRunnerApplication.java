package com.eo.sentinel.runner;

import com.eo.sentinel.runner.analysis.ClaudeInvoker;
import com.eo.sentinel.runner.analysis.ProcessClaudeInvoker;
import com.eo.sentinel.runner.analysis.ResultValidator;
import com.eo.sentinel.runner.cli.AnalyzeCommand;
import com.eo.sentinel.runner.cli.DailyCommand;
import com.eo.sentinel.runner.cli.DaemonCommand;
import com.eo.sentinel.runner.cli.RunnerCommand;
import com.eo.sentinel.runner.cli.StatusCommand;
import com.eo.sentinel.runner.cli.SubmitCommand;
import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.client.BackendHealthClient;
import com.eo.sentinel.runner.client.LokiClient;
import com.eo.sentinel.runner.config.RunnerProperties;
import com.eo.sentinel.runner.job.AnalysisService;
import com.eo.sentinel.runner.job.BackendWaker;
import com.eo.sentinel.runner.job.Daemon;
import com.eo.sentinel.runner.job.JobProcessor;
import com.eo.sentinel.runner.source.SourceResolver;
import com.eo.sentinel.runner.workspace.WorkspaceBuilder;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

@SpringBootApplication
@EnableConfigurationProperties(RunnerProperties.class)
public class EoSentinelRunnerApplication implements CommandLineRunner, ExitCodeGenerator {

    private final RunnerProperties props;
    private final JsonMapper mapper;
    private int exitCode;

    public EoSentinelRunnerApplication(RunnerProperties props, JsonMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public void run(String... args) {
        RunnerProperties.Backend be = props.backend();
        BackendClient backend = new BackendClient(be.baseUrl(), be.apiKey(), Duration.ofSeconds(be.timeoutSeconds()),
                mapper);
        RunnerProperties.Grafana gr = props.grafana();
        LokiClient loki = new LokiClient(gr.baseUrl(), gr.datasourceUid(), gr.token(),
                Duration.ofSeconds(gr.timeoutSeconds()), mapper, gr.pageSize(), gr.maxLines(), gr.maxBytes(),
                gr.chunkHours());
        SourceResolver sources = new SourceResolver(props.source().repositories(), props.source().infoUrl(), mapper);
        WorkspaceBuilder workspaces = new WorkspaceBuilder(props.paths().workspacesDir(), mapper);
        JobProcessor processor = new JobProcessor(backend, loki, sources, workspaces, props, mapper);
        ClaudeInvoker claude = new ProcessClaudeInvoker(props.claude().executable(), props.claude().extraArgs(),
                mapper);
        AnalysisService analysis = new AnalysisService(backend, claude, new ResultValidator(mapper),
                props.paths().workspacesDir(), mapper, Duration.ofMinutes(props.claude().timeoutMinutes()),
                props.daemon().heartbeatSeconds());
        Daemon daemon = new Daemon(backend, processor, props.daemon().autoAnalyse() ? analysis : null, props.daemon(),
                new VersionInfo().version(), hostname());

        BackendHealthClient health = new BackendHealthClient(be.baseUrl(), Duration.ofSeconds(10));
        List<StatusCommand.Check> checks = List.of(
                new StatusCommand.Check("Runner key", () -> "accepted; " + backend.jobsByStatus("READY_FOR_REVIEW")
                        .size() + " jobs waiting for analysis"),
                new StatusCommand.Check("Grafana", loki::ping),
                new StatusCommand.Check("Source", () -> {
                    var resolved = sources.resolve();
                    if (resolved.shas().isEmpty()) {
                        throw new IllegalStateException("no repository found under runner.source.repositories");
                    }
                    return resolved.shas() + " via " + resolved.source();
                }));

        CommandLine cli = new CommandLine(new RunnerCommand());
        cli.addSubcommand(new StatusCommand(health, checks));
        cli.addSubcommand(new DaemonCommand(daemon));
        // The daily run always analyses: it is the one command that takes a day from logs to findings. It wakes
        // the sleeping backend first; a single health check may wait a minute while the service starts.
        RunnerProperties.Daily daily = props.daily();
        BackendWaker waker = new BackendWaker(new BackendHealthClient(be.baseUrl(), Duration.ofSeconds(60)),
                Duration.ofMinutes(daily.wakeMinutes()), Duration.ofSeconds(daily.wakeCheckSeconds()));
        cli.addSubcommand(new DailyCommand(new Daemon(backend, processor, analysis, props.daemon(),
                new VersionInfo().version(), hostname(), waker), daily));
        cli.addSubcommand(new AnalyzeCommand(analysis, backend));
        cli.addSubcommand(new SubmitCommand(analysis));
        exitCode = args.length == 0 ? printUsage(cli) : cli.execute(args);
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (java.io.IOException e) {
            return "unknown";
        }
    }

    private static int printUsage(CommandLine cli) {
        cli.usage(cli.getOut());
        return 0;
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(EoSentinelRunnerApplication.class, args)));
    }

    /** Version from the jar manifest, or "dev" when run from source. */
    private static final class VersionInfo {
        String version() {
            String v = EoSentinelRunnerApplication.class.getPackage().getImplementationVersion();
            return v == null ? "dev" : v;
        }
    }
}
