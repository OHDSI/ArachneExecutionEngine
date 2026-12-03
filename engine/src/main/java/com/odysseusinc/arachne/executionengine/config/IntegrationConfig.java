/*
 *
 * Copyright 2018 Odysseus Data Services, inc.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Company: Odysseus Data Services, Inc.
 * Product Owner/Architecture: Gregory Klebanov
 * Authors: Pavel Grafkin, Alexandr Ryabokon, Vitaly Koulakov, Anton Gackovka, Maria Pozhidaeva, Mikhail Mironov
 * Created: March 24, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.config;

import com.odysseusinc.arachne.executionengine.config.properties.CallbackDestinations;
import org.apache.hc.client5.http.classic.HttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionManager;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.apache.hc.client5.http.ssl.TrustAllStrategy;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import javax.net.ssl.SSLContext;
import java.security.KeyManagementException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;


@Configuration
@EnableConfigurationProperties(CallbackDestinations.class)
public class IntegrationConfig {

    @Bean(name = "nodeRestTemplate")
    public RestTemplate centralRestTemplate(HttpClient httpClient) {
        // DataNode and WebAPI callbacks historically use epoch milliseconds for Date fields.
        JsonMapper mapper = JsonMapper.builder().enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();
        RestTemplate template = new RestTemplate(HttpMessageConverters.forClient()
                .withJsonConverter(new JacksonJsonHttpMessageConverter(mapper)).build());
        template.setRequestFactory(new HttpComponentsClientHttpRequestFactory(httpClient));
        return template;
    }

    @Configuration
    @ConditionalOnProperty(value = "server.ssl.strictMode", havingValue = "false")
    public static class nonStrictSSLSecurityConfig {
        @Bean
        public HttpClient getHttpClient() throws NoSuchAlgorithmException, KeyStoreException, KeyManagementException {
            SSLContext context = SSLContextBuilder.create().loadTrustMaterial(TrustAllStrategy.INSTANCE).build();
            SSLConnectionSocketFactory socketFactory = new SSLConnectionSocketFactory(context, NoopHostnameVerifier.INSTANCE);
            HttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create().setSSLSocketFactory(socketFactory).build();
            return HttpClients.custom().disableRedirectHandling().setConnectionManager(connectionManager).build();
        }
    }

    @Configuration
    @ConditionalOnProperty(value = "server.ssl.strictMode", havingValue = "true", matchIfMissing = true)
    public static class strictSSLSecurityConfig {

        @Bean
        public HttpClient getHttpClient(SslBundles bundles) {
            if (!bundles.getBundleNames().contains("callbacks")) {
                return HttpClients.custom().disableRedirectHandling().build();
            }

            SslBundle bundle = bundles.getBundle("callbacks");
            var tls = ClientTlsStrategyBuilder.create()
                    .setSslContext(bundle.createSslContext())
                    .setTlsVersions(bundle.getOptions().getEnabledProtocols())
                    .setCiphers(bundle.getOptions().getCiphers())
                    .buildClassic();
            var connections = PoolingHttpClientConnectionManagerBuilder.create().setTlsSocketStrategy(tls).build();
            return HttpClients.custom().disableRedirectHandling().setConnectionManager(connections).build();
        }
    }
}
