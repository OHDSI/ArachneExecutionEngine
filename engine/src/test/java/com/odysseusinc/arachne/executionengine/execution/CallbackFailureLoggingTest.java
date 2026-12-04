package com.odysseusinc.arachne.executionengine.execution;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisResultDTO;
import com.odysseusinc.arachne.executionengine.config.CallbackHttpLogging;
import com.odysseusinc.arachne.executionengine.config.CallbackRetryConfig;
import com.odysseusinc.arachne.executionengine.config.IntegrationConfig;
import com.odysseusinc.arachne.executionengine.util.ResultSnapshots;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class CallbackFailureLoggingTest {
    @Test
    void retriesAndFinalFailureKeepCredentialsOutOfApplicationAndHttpTraceLogs() throws Exception {
        String password = "callback-canary 17";
        String privateBody = "private-receiver-diagnostic";
        List<URI> requests = new CopyOnWriteArrayList<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI());
                exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
                if ("/trace-control".equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(204, -1);
                    return;
                }
                byte[] body = (privateBody + " " + password).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.start();
        try {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(SslAutoConfiguration.class))
                    .withUserConfiguration(IntegrationConfig.class, CallbackRetryConfig.class,
                            CallbackHttpLogging.class, CallbackService.class)
                    .withBean(ResultSnapshots.class, () -> mock(ResultSnapshots.class))
                    .withPropertyValues("callback.allowed-origins=" + origin, "callback.retry.success.max-attempts=3",
                            "callback.retry.success.backoff-policy.initial-interval-ms=1",
                            "callback.retry.success.backoff-policy.max-interval-ms=2")
                    .run(context -> {
                        var service = context.getBean(CallbackService.class);
                        var result = new AnalysisResultDTO();
                        result.setId(42L);
                        result.setError(privateBody);
                        String url = origin + "/result/{id}/{password}";
                        var status = new AnalysisRequestDTO();
                        status.setId(42L);
                        status.setCallbackPassword(password);
                        status.setUpdateStatusCallback(origin + "/status/{id}?token={password}");

                        String logs = captureHttpAndRetryLogs(() -> {
                            service.updateAnalysisStatus(status, "EXECUTE", "");
                            service.sendResults(result, null, url, password);
                            assertThat(requests).extracting(URI::getPath).containsExactly("/status/42",
                                    "/result/42/" + password, "/result/42/" + password, "/result/42/" + password);
                            assertThat(requests.getFirst().getQuery()).isEqualTo("token=" + password);

                            context.getBean("nodeRestTemplate", RestTemplate.class)
                                    .getForEntity(origin + "/trace-control", String.class);
                            server.stop(0);
                            service.sendResults(result, null, url, password);
                        });
                        assertThat(logs).doesNotContain("callback-canary", privateBody, "/result/42/", "token=")
                                .contains("/trace-control", "status callback failed (HTTP 500)");
                        for (String reason : List.of("HTTP 500", "ResourceAccessException")) {
                            assertThat(logs).contains("Execution [42] retrying result callback (attempt 2, previous failure: " + reason + ")",
                                    "Execution [42] retrying result callback (attempt 3, previous failure: " + reason + ")",
                                    "Execution [42] result callback failed after 3 attempt(s) (" + reason + ")");
                        }
                    });
        } finally {
            server.stop(0);
        }
    }

    private static String captureHttpAndRetryLogs(Runnable verification) {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        var root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        var capture = new ListAppender<ILoggingEvent>();
        var layout = new PatternLayout();
        layout.setContext(context);
        layout.setPattern("%msg%n%ex");
        layout.start();
        capture.start();
        root.addAppender(capture);
        List<Runnable> restore = new ArrayList<>();
        try {
            for (String name : List.of("org.apache.hc", "org.springframework.web.client", "org.springframework.retry")) {
                var logger = context.getLogger(name);
                Level previous = logger.getLevel();
                restore.add(() -> logger.setLevel(previous));
                logger.setLevel(Level.TRACE);
            }
            verification.run();
            return capture.list.stream().map(layout::doLayout).collect(Collectors.joining());
        } finally {
            restore.forEach(Runnable::run);
            root.detachAppender(capture);
            capture.stop();
            layout.stop();
        }
    }
}
