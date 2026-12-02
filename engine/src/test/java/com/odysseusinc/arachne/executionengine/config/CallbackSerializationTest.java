package com.odysseusinc.arachne.executionengine.config;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisResultDTO;
import java.util.Date;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CallbackSerializationTest {
    @Test
    void writesEpochMillisecondsInTheMultipartResult() throws Exception {
        try (var httpClient = HttpClients.createDefault()) {
            var template = new IntegrationConfig().centralRestTemplate(httpClient);
            var server = MockRestServiceServer.bindTo(template).build();
            server.expect(requestTo("http://node/result"))
                    .andExpect(content().string(containsString("\"requested\":1796119200000")))
                    .andRespond(withSuccess());

            var result = new AnalysisResultDTO();
            result.setRequested(new Date(1796119200000L));
            var parts = new LinkedMultiValueMap<String, Object>();
            var headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            parts.add("analysisResult", new HttpEntity<>(result, headers));
            template.postForEntity("http://node/result", parts, String.class);
            server.verify();
        }
    }
}
