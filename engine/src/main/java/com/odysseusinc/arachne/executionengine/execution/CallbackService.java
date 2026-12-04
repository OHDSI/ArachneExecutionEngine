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

package com.odysseusinc.arachne.executionengine.execution;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisExecutionStatusDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisResultDTO;
import com.odysseusinc.arachne.executionengine.aspect.FileDescriptorCount;
import com.odysseusinc.arachne.executionengine.config.CallbackHttpLogging;
import com.odysseusinc.arachne.executionengine.config.properties.CallbackDestinations;
import com.odysseusinc.arachne.executionengine.util.ResultFiles;
import com.odysseusinc.arachne.executionengine.util.AutoCloseWrapper;
import com.odysseusinc.arachne.executionengine.util.ResultSnapshots;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Date;
import java.util.List;

@Slf4j
@Service
public class CallbackService {
    private final ResultSnapshots snapshots;

    public CallbackService(ResultSnapshots snapshots) {
        this.snapshots = snapshots;
    }

    @Autowired
    @Qualifier("nodeRestTemplate")
    private RestTemplate nodeRestTemplate;
    @Autowired
    @Qualifier("successCallbackRetryTemplate")
    private RetryTemplate successfulRetryTemplate;

    @Autowired
    private CallbackDestinations destinations;

    public void validateCallbacks(AnalysisRequestDTO request) {
        callbackUri(request.getUpdateStatusCallback(), request.getId(), request.getCallbackPassword());
        callbackUri(request.getResultCallback(), request.getId(), request.getCallbackPassword());
    }

    public static class InvalidCallbackDestination extends IllegalArgumentException {
        public InvalidCallbackDestination() {
            super("Both callback URLs must use an origin configured in callback.allowed-origins.");
        }
    }

    private URI callbackUri(String template, Long id, String password) {
        if (template == null || template.isBlank()) {
            throw new InvalidCallbackDestination();
        }
        URI uri;
        try {
            uri = nodeRestTemplate.getUriTemplateHandler().expand(template, id, password);
        } catch (IllegalArgumentException e) {
            throw new InvalidCallbackDestination();
        }
        if (!destinations.permits(uri)) {
            throw new InvalidCallbackDestination();
        }
        return uri;
    }

    private ResponseEntity<String> post(URI uri, HttpEntity<?> entity) {
        var response = CallbackHttpLogging.withoutTransportLogs(() ->
                nodeRestTemplate.exchange(uri, HttpMethod.POST, entity, String.class));
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new RestClientResponseException("Unsuccessful callback", response.getStatusCode(),
                    "", null, null, null);
        }
        return response;
    }

    private static String failureReason(Throwable failure) {
        if (failure instanceof RestClientResponseException response) {
            return "HTTP " + response.getStatusCode().value();
        }
        return failure.getClass().getSimpleName();
    }

    @Async
    @FileDescriptorCount
    public void updateAnalysisStatus(AnalysisRequestDTO analysis, String stage, String logs) {
        Long id = analysis.getId();
        log.info("Execution [{}] sending status [{}], {} chars of log", id, stage, logs.length());
        AnalysisExecutionStatusDTO status = new AnalysisExecutionStatusDTO(id, stage, logs, new Date());
        HttpEntity<AnalysisExecutionStatusDTO> entity = new HttpEntity<>(status);
        URI url = callbackUri(analysis.getUpdateStatusCallback(), id, analysis.getCallbackPassword());
        try {
            post(url, entity);
        } catch (RestClientException ex) {
            log.error("Execution [{}] status callback failed ({})", id, failureReason(ex));
        }
    }

    public AutoCloseWrapper<List<FileSystemResource>> packResults(
            AnalysisRequestDTO analysis, File resultDir, Boolean compressedResult, Long chunkSize, String stdout
    ) throws IOException {
        int stdoutBytes = stdout == null ? 0 : stdout.getBytes(StandardCharsets.UTF_8).length;
        ResultFiles snapshot = snapshots.collect(resultDir.toPath(), analysis.getResultExclusions(), stdoutBytes);
        try {
            List<File> files = compressedResult
                    ? snapshot.compress(analysis.getId() + "_result.zip", chunkSize) : snapshot.files();
            return AutoCloseWrapper.of(files.stream().map(FileSystemResource::new).toList(), snapshot::close);
        } catch (IOException | RuntimeException | Error e) {
            snapshot.close();
            throw e;
        }
    }

    public void sendResults(AnalysisResultDTO result, Collection<FileSystemResource> files, String url, String password) {
        Long id = result.getId();
        URI destination = callbackUri(url, id, password);
        successfulRetryTemplate.execute(
                ctx -> {
                    Throwable t = ctx.getLastThrowable();
                    if (t == null) {
                        log.info("Execution [{}] sending result", id);
                    } else {
                        log.info("Execution [{}] retrying result callback (attempt {}, previous failure: {})",
                                id, ctx.getRetryCount() + 1, failureReason(t));
                    }
                    ResponseEntity<String> sent = executeSend(result, files, destination);
                    log.info("Execution [{}] result status sent, response HTTP {}", id, sent.getStatusCode());
                    return sent;
                },
                ctx -> {
                    log.error("Execution [{}] result callback failed after {} attempt(s) ({})",
                            id, ctx.getRetryCount(), failureReason(ctx.getLastThrowable()));
                    return null;
                }
        );
    }

    private ResponseEntity<String> executeSend(AnalysisResultDTO analysisResult, Collection<FileSystemResource> files, URI destination) {
        HttpHeaders jsonHeader = new HttpHeaders();
        jsonHeader.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<AnalysisResultDTO> analysisRequestHttpEntity = new HttpEntity<>(analysisResult, jsonHeader);
        LinkedMultiValueMap<String, Object> multipartRequest = new LinkedMultiValueMap<>();
        multipartRequest.add("analysisResult", analysisRequestHttpEntity);
        if (files != null) {
            files.forEach(f -> multipartRequest.add("file", f));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        HttpEntity<LinkedMultiValueMap<String, Object>> entity = new HttpEntity<>(multipartRequest, headers);
        return post(destination, entity);
    }

}
