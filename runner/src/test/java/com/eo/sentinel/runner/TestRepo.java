package com.eo.sentinel.runner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Builds a throwaway git repository holding a tiny copy of the EO backend sources. */
public final class TestRepo {

    private TestRepo() {
    }

    public static final String ORDER_SERVICE = """
            package com.example.shop.service;

            public class OrderService {
                private final String password = "hunter2-from-code";

                public void placeOrder(Order order) {
                    order.getId(); // line 88 in the real file: NPE when order is null
                }
            }
            """;

    public static void create(Path dir) throws IOException, InterruptedException {
        Files.createDirectories(dir.resolve("src/main/java/com/example/shop/service"));
        Files.createDirectories(dir.resolve("src/main/java/com/example/shop/controller"));
        Files.writeString(dir.resolve("src/main/java/com/example/shop/service/OrderService.java"), ORDER_SERVICE,
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("src/main/java/com/example/shop/controller/OrderController.java"),
                "package com.example.shop.controller;\npublic class OrderController {}\n", StandardCharsets.UTF_8);
        git(dir, "init", "-q");
        git(dir, "add", "-A");
        git(dir, "-c", "user.email=t@example.test", "-c", "user.name=Test", "commit", "-q", "-m", "init");
    }

    public static String head(Path dir) throws IOException, InterruptedException {
        return git(dir, "rev-parse", "HEAD").trim();
    }

    private static String git(Path dir, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + out);
        }
        return out;
    }
}
