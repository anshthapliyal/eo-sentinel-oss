package com.eo.sentinel.runner.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eo.sentinel.runner.Fixtures;
import com.eo.sentinel.runner.TestRepo;
import com.eo.sentinel.runner.config.RunnerProperties.Repo;
import com.eo.sentinel.runner.group.EventGrouper;
import com.eo.sentinel.runner.group.IncidentGroup;
import com.eo.sentinel.runner.parse.LogParser;
import com.eo.sentinel.runner.parse.StackAnalyzer;
import com.eo.sentinel.runner.sanitise.Redactor;
import com.eo.sentinel.runner.source.SourceCollector.SourceFile;
import com.eo.sentinel.runner.source.SourceResolver.Resolved;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class SourceTest {

    @TempDir
    Path tmp;

    private Path repoDir() throws Exception {
        Path dir = tmp.resolve("backend");
        TestRepo.create(dir);
        return dir;
    }

    @Test
    void gitRepoReadsFromACommitWithoutTouchingTheWorkingTree() throws Exception {
        Path dir = repoDir();
        GitRepo repo = new GitRepo(dir);
        String sha = TestRepo.head(dir);
        Files.writeString(dir.resolve("src/main/java/com/example/shop/service/OrderService.java"), "changed on disk");

        assertThat(repo.exists()).isTrue();
        assertThat(repo.resolve("HEAD")).contains(sha);
        assertThat(repo.resolve("does-not-exist")).isEmpty();
        assertThat(repo.listFiles(sha)).contains("src/main/java/com/example/shop/service/OrderService.java");
        assertThat(repo.show(sha, "src/main/java/com/example/shop/service/OrderService.java", 100_000))
                .isEqualTo(TestRepo.ORDER_SERVICE);
        assertThat(repo.show(sha, "src/main/java/com/example/shop/service/OrderService.java", 10)).hasSize(10);
    }

    @Test
    void gitRepoRefusesAnyOtherCommand() throws Exception {
        GitRepo repo = new GitRepo(repoDir());
        var run = GitRepo.class.getDeclaredMethod("run", List.class, int.class);
        run.setAccessible(true);

        assertThatThrownBy(() -> {
            try {
                run.invoke(repo, List.of("push", "origin"), 100);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }).isInstanceOf(IllegalStateException.class).hasMessageContaining("not allowed");
    }

    @Test
    void resolverFallsBackToTheLocalHeadAndSaysSo() throws Exception {
        Path dir = repoDir();
        SourceResolver resolver = new SourceResolver(Map.of("backend", new Repo(dir.toString(), "main")), "",
                JsonMapper.builder().build());

        Resolved r = resolver.resolve();

        assertThat(r.shas()).containsEntry("backend", TestRepo.head(dir));
        assertThat(r.source()).isEqualTo("LOCAL_HEAD");
    }

    @Test
    void resolverSkipsAMissingRepository() {
        SourceResolver resolver = new SourceResolver(Map.of("backend", new Repo(tmp.resolve("nope").toString(), "main")),
                "", JsonMapper.builder().build());

        Resolved r = resolver.resolve();

        assertThat(r.shas()).isEmpty();
        assertThat(r.source()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void collectorGathersApplicationFramesAndControllersAndRedactsCode() throws Exception {
        Path dir = repoDir();
        var parsed = new LogParser().parse(Fixtures.lines(Fixtures.npeRequest("t1", 7)));
        List<IncidentGroup> groups = new EventGrouper(new StackAnalyzer("com.example.shop"), new Redactor())
                .group(parsed.events());
        Resolved resolved = new SourceResolver(Map.of("backend", new Repo(dir.toString(), "main")), "",
                JsonMapper.builder().build()).resolve();

        List<SourceFile> files = new SourceCollector("com.example.shop", 40, 400_000, 65_536, new Redactor())
                .collect(groups, resolved);

        assertThat(files).extracting(SourceFile::path).contains(
                "src/main/java/com/example/shop/service/OrderService.java",
                "src/main/java/com/example/shop/controller/OrderController.java");
        SourceFile service = files.stream().filter(f -> f.path().endsWith("OrderService.java")).findFirst().orElseThrow();
        assertThat(service.id()).startsWith("S");
        assertThat(service.sha()).isEqualTo(TestRepo.head(dir));
        assertThat(service.content()).contains("class OrderService").doesNotContain("hunter2-from-code");
    }

    @Test
    void collectorHonoursTheFileLimit() throws Exception {
        Path dir = repoDir();
        var parsed = new LogParser().parse(Fixtures.lines(Fixtures.npeRequest("t1", 7)));
        List<IncidentGroup> groups = new EventGrouper(new StackAnalyzer("com.example.shop"), new Redactor())
                .group(parsed.events());
        Resolved resolved = new SourceResolver(Map.of("backend", new Repo(dir.toString(), "main")), "",
                JsonMapper.builder().build()).resolve();

        assertThat(new SourceCollector("com.example.shop", 1, 400_000, 65_536, new Redactor()).collect(groups, resolved))
                .hasSize(1);
    }
}
