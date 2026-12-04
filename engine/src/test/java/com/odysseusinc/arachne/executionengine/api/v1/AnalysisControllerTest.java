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
 * Created: April 03, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.commons.types.DBMSType;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestStatusDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.executionengine.ExecutionEngineStarter;
import com.odysseusinc.arachne.executionengine.execution.r.TarballResourceLimits;
import org.mockito.Answers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.Date;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@TestPropertySource(locations = "classpath:application-test.properties")
@SpringBootTest(classes = ExecutionEngineStarter.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = "classpath:application-test.properties")
public class AnalysisControllerTest {
    // This HTTP dispatch test runs without a Linux cgroup delegation.
    @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS)
    private TarballResourceLimits tarballLimits;

    private final static Logger log = LoggerFactory.getLogger(AnalysisControllerTest.class);
    @Value("${server.port}")
    private Integer serverPort;
    @Value("${cdm.dbms}")
    private String cdmDbms;
    @Value("${cdm.name}")
    private String name;
    @Value("${cdm.jdbc_url}")
    private String cdmJdbcUrl;
    @Value("${cdm.username}")
    private String cdmUsername;
    @Value("${cdm.password}")
    private String cdmPassword;
    private static RestTemplate restTemplate;

    private static final String BASE_URL = "http://localhost";

    static volatile AtomicBoolean updateStatusIsOk;
    static volatile AtomicBoolean resultIsOk;
    static CountDownLatch latch;

    private DBMSType dbmsType = DBMSType.POSTGRESQL;

    @BeforeAll
    public static void getRestTemplate() {

        restTemplate = new RestTemplate();
    }

    @BeforeEach
    public void setResultIsOk() {

        latch = new CountDownLatch(2);
        updateStatusIsOk = new AtomicBoolean(false);
        resultIsOk = new AtomicBoolean(false);
        for(DBMSType type : DBMSType.values()) {
            if (Objects.equals(type.getOhdsiDB(), cdmDbms)) {
                dbmsType = type;
            }
        }
    }

    @Test
    public void test01AnalysisController_Analyze() {

        String URL = BASE_URL + ":" + serverPort + AnalysisController.REST_API_MAIN + AnalysisController.REST_API_ANALYZE;
        AnalysisSyncRequestDTO analysis = getAnalysis();
        analysis.setExecutableFileName("MainAnalysis.R");
        analysis.setId(1L);
        HttpEntity<LinkedMultiValueMap<String, Object>> requestEntity = getRequestEntity(analysis, getRFiles());
        ResponseEntity<AnalysisRequestStatusDTO> exchange = restTemplate.exchange(
                URL,
                HttpMethod.POST, requestEntity,
                AnalysisRequestStatusDTO.class);
        assertEquals(AnalysisRequestTypeDTO.R, exchange.getBody().getType());
    }

    @Test
    public void test02AnalysisController_Analyze() {

        String URL = BASE_URL + ":" + serverPort + AnalysisController.REST_API_MAIN + AnalysisController.REST_API_ANALYZE;
        AnalysisRequestDTO analysis = getAnalysis();
        analysis.setExecutableFileName("SQL_Request.sql");
        analysis.setId(2L);
        HttpEntity<LinkedMultiValueMap<String, Object>> requestEntity = getRequestEntity(analysis, getSqlFiles());
        ResponseEntity<AnalysisRequestStatusDTO> exchange = restTemplate.exchange(
                URL,
                HttpMethod.POST, requestEntity,
                AnalysisRequestStatusDTO.class);
        assertEquals(AnalysisRequestTypeDTO.SQL, exchange.getBody().getType());
    }

    @Test
    public void test03AnalysisController_AnalyzeValidationError() {
        String URL = BASE_URL + ":" + serverPort + AnalysisController.REST_API_MAIN + AnalysisController.REST_API_ANALYZE;
        AnalysisRequestDTO analysis = getAnalysis();
        analysis.setId(null);
        HttpEntity<LinkedMultiValueMap<String, Object>> requestEntity = getRequestEntity(analysis, null);
        Throwable throwable = assertThrows(HttpClientErrorException.class, () -> restTemplate.exchange(
                URL,
                HttpMethod.POST, requestEntity,
                String.class));
        assertEquals(HttpClientErrorException.BadRequest.class, throwable.getClass());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/analyze", "/analyze/sync"})
    void rejectsUnsupportedKerberos(String endpoint) {
        AnalysisRequestDTO analysis = getAnalysis();
        analysis.getDataSource().setUseKerberos(true);
        var request = getRequestEntity(analysis, getRFiles());
        String url = BASE_URL + ":" + serverPort + AnalysisController.REST_API_MAIN + endpoint;

        var rejection = assertThrows(HttpClientErrorException.BadRequest.class,
                () -> restTemplate.postForEntity(url, request, String.class));
        assertEquals("The execution engine no longer supports Kerberos authentication.",
                rejection.getResponseBodyAs(ProblemDetail.class).getDetail());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsUnregisteredStatusOrResultCallback(boolean result) {
        AnalysisRequestDTO analysis = getAnalysis();
        if (result) {
            analysis.setResultCallback("https://unregistered.example/results");
        } else {
            analysis.setUpdateStatusCallback("https://unregistered.example/status");
        }
        var url = BASE_URL + ":" + serverPort + AnalysisController.REST_API_MAIN + "/analyze";
        var rejection = assertThrows(HttpClientErrorException.BadRequest.class,
                () -> restTemplate.postForEntity(url, getRequestEntity(analysis, getRFiles()), String.class));
        assertEquals("Both callback URLs must use an origin configured in callback.allowed-origins.",
                rejection.getResponseBodyAs(ProblemDetail.class).getDetail());
    }

    private AnalysisRequestDTO getAnalysis() {

        AnalysisRequestDTO analysis = new AnalysisRequestDTO();
        analysis.setId(5L);
        analysis.setExecutableFileName("MainAnalysis.R");
        analysis.setCallbackPassword("password");
        analysis.setUpdateStatusCallback(BASE_URL + ":" + serverPort + "/submissions/{id}/update/{password}");
        analysis.setResultCallback(BASE_URL + ":" + serverPort + "/submissions/{id}/result/{password}");
        analysis.setRequested(new Date());
        DataSourceUnsecuredDTO dataSource = new DataSourceUnsecuredDTO();
        dataSource.setName(name);
        dataSource.setType(dbmsType);
        dataSource.setConnectionString(cdmJdbcUrl);
        dataSource.setUsername(cdmUsername);
        dataSource.setPassword(cdmPassword);
        dataSource.setCdmSchema("V5_0");
        analysis.setDataSource(dataSource);
        return analysis;
    }

    private static HttpEntity<LinkedMultiValueMap<String, Object>> getRequestEntity(AnalysisSyncRequestDTO analysis, ClassPathResource... files) {

        HttpHeaders jsonHeader = new HttpHeaders();
        jsonHeader.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<AnalysisSyncRequestDTO> analysisRequestHttpEntity = new HttpEntity<>(analysis, jsonHeader);
        LinkedMultiValueMap<String, Object> multipartRequest = new LinkedMultiValueMap<>();
        multipartRequest.add("analysisRequest", analysisRequestHttpEntity);
        if (files != null) {
            Arrays.stream(files).forEach(f -> multipartRequest.add("file", f));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.add("arachne-attach-cdm-metadata", "false");
        return new HttpEntity<>(multipartRequest, headers);
    }

    private static ClassPathResource[] getRFiles() {

        return new ClassPathResource[]{
                new ClassPathResource("analysisRequest/MainAnalysis.R"),
                new ClassPathResource("analysisRequest/HelperFunctions.R"),
                new ClassPathResource("analysisRequest/TxPath parameterized.sql"),
        };
    }

    private static ClassPathResource[] getSqlFiles() {

        return new ClassPathResource[]{
                new ClassPathResource("sqlRequest/SQL_Request.sql"),
                new ClassPathResource("sqlRequest/SQL_Request_2.sql"),
                new ClassPathResource("sqlRequest/SQL_Request_3.sql")
        };
    }

}
