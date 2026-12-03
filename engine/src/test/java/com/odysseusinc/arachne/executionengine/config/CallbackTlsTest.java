package com.odysseusinc.arachne.executionengine.config;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertPathBuilderException;
import java.util.Base64;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CallbackTlsTest {
    private static final String PASSWORD = "test-password";
    @TempDir
    static Path temp;
    private static HttpsServer receiver;

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SslAutoConfiguration.class))
            .withUserConfiguration(IntegrationConfig.class);

    @BeforeAll
    static void startReceiver() throws Exception {
        Path store = temp.resolve("receiver.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process setup = new ProcessBuilder(keytool, "-genkeypair", "-alias", "receiver",
                "-keystore", store.toString(), "-storetype", "PKCS12", "-storepass", PASSWORD,
                "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=DNS:localhost")
                .redirectErrorStream(true).start();
        String output = new String(setup.getInputStream().readAllBytes());
        assertThat(setup.waitFor()).as(output).isZero();
        var keys = KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray());
        var pem = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keys.getCertificate("receiver").getEncoded());
        Files.writeString(temp.resolve("trusted.pem"), "-----BEGIN CERTIFICATE-----\n" + pem + "\n-----END CERTIFICATE-----\n");

        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, PASSWORD.toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        receiver = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.setHttpsConfigurator(new HttpsConfigurator(tls));
        receiver.createContext("/callback", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(204, -1);
            }
        });
        receiver.start();
    }

    @AfterAll
    static void stopReceiver() {
        if (receiver != null) {
            receiver.stop(0);
        }
    }

    @Test
    void rejectsUntrustedCertificateWithPackagedDefaults() {
        context.withInitializer(new ConfigDataApplicationContextInitializer()).run(app ->
                assertThat(tlsFailure(app.getBean("nodeRestTemplate", RestTemplate.class), "127.0.0.1"))
                        .hasRootCauseInstanceOf(CertPathBuilderException.class));
    }

    @Test
    void verifiesTrustAndHostnameWhenStrictModeIsUnspecified() {
        context.withPropertyValues("spring.ssl.bundle.pem.callbacks.truststore.certificate=" + temp.resolve("trusted.pem").toUri())
                .run(app -> {
                    var callbacks = app.getBean("nodeRestTemplate", RestTemplate.class);
                    assertThat(callbacks.postForEntity(url("localhost"), "status", Void.class).getStatusCode().value())
                            .isEqualTo(204);
                    assertThat(tlsFailure(callbacks, "127.0.0.1").getCause()).isInstanceOf(SSLException.class);
                });
    }

    private static ResourceAccessException tlsFailure(RestTemplate callbacks, String host) {
        return assertThrows(ResourceAccessException.class,
                () -> callbacks.postForEntity(url(host), "status", Void.class));
    }

    private static String url(String host) {
        return "https://" + host + ":" + receiver.getAddress().getPort() + "/callback";
    }
}
