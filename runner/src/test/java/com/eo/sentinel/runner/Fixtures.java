package com.eo.sentinel.runner;

import com.eo.sentinel.runner.client.LokiClient.LogLine;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Synthetic log fixtures shaped like typical Spring Boot Logback output; no real users or systems. */
public final class Fixtures {

    public static final String STREAM = "container_name=/demo-shop-backend";
    public static final Instant BASE = Instant.parse("2026-11-26T04:45:30Z");

    private Fixtures() {
    }

    /** One Loki entry per line, a millisecond apart, like the real stream. */
    public static List<LogLine> lines(String... texts) {
        return lines(BASE, texts);
    }

    public static List<LogLine> lines(Instant start, String... texts) {
        List<LogLine> out = new ArrayList<>();
        long ts = start.getEpochSecond() * 1_000_000_000L;
        for (String text : texts) {
            out.add(new LogLine(STREAM, ts, text));
            ts += 1_000_000L;
        }
        return out;
    }

    public static String header(String level, String logger, String trace, String message) {
        return "2026-11-26 10:15:30.123 [http-nio-8080-exec-1] " + String.format("%-5s", level) + " " + logger
                + " - [" + trace + " userId=42 sessionId=no-session] " + message;
    }

    /** A request that fails with a NullPointerException inside OrderService, as the aspect and handler log it. */
    public static String[] npeRequest(String trace, int orderId) {
        return new String[] {
            header("INFO", "com.example.shop.common.logging.LoggingAspect", trace, "OrderController.placeOrder : Execution Start"),
            header("INFO", "com.example.shop.common.logging.LoggingAspect", trace, "OrderService.placeOrder : Execution Start"),
            header("INFO", "com.example.shop.common.logging.LoggingAspect", trace, "OrderService.placeOrder : Execution Failed"),
            header("ERROR", "com.example.shop.common.advice.ApplicationExceptionHandler", trace,
                    "[handleRunTimeException] Exception Occurred"),
            "java.lang.NullPointerException: Cannot invoke \"Order.getId()\" because order " + orderId
                    + " is null",
            "\tat com.example.shop.service.OrderService.placeOrder(OrderService.java:88)",
            "\tat com.example.shop.service.OrderService$$SpringCGLIB$$0.placeOrder(<generated>)",
            "\tat com.example.shop.controller.OrderController.placeOrder(OrderController.java:31)",
            "\tat org.springframework.web.method.support.InvocableHandlerMethod.invoke(InvocableHandlerMethod.java:205)",
            "\tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)"
        };
    }

    public static String[] concat(String[]... parts) {
        List<String> all = new ArrayList<>();
        for (String[] p : parts) {
            all.addAll(List.of(p));
        }
        return all.toArray(new String[0]);
    }
}
