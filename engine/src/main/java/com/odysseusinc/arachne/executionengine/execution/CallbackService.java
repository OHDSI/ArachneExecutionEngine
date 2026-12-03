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
import com.odysseusinc.arachne.executionengine.config.properties.CallbackDestinations;
import com.odysseusinc.arachne.executionengine.util.ResultFiles;
import com.odysseusinc.arachne.executionengine.util.AutoCloseWrapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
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
import org.springframework.web.client.RestTemplate;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.Collection;
import java.util.Date;
import java.util.List;

@Slf4j
@Service
public class CallbackService {
    @Value("${submission.cleanupResults}")
    private boolean cleanupResults;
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
        var response = nodeRestTemplate.exchange(uri, HttpMethod.POST, entity, String.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new RestClientException("Callback returned HTTP " + response.getStatusCode().value());
        }
        return response;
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
            log.error("Execution [{}] status callback failed ({})", id, ex.getClass().getSimpleName());
        }
    }

    public AutoCloseWrapper<List<FileSystemResource>> packResults(
            AnalysisRequestDTO analysis, File resultDir, Boolean compressedResult, Long chunkSize
    ) throws IOException {
        ResultFiles snapshot = null;
        try {
            snapshot = ResultFiles.collect(resultDir.toPath(), analysis.getResultExclusions());
            List<File> files = compressedResult
                    ? snapshot.compress(analysis.getId() + "_result.zip", chunkSize) : snapshot.files();
            ResultFiles prepared = snapshot;
            return AutoCloseWrapper.of(files.stream().map(FileSystemResource::new).toList(), () -> {
                prepared.close();
                if (cleanupResults) {
                    FileUtils.deleteQuietly(resultDir);
                }
            });
        } catch (IOException | RuntimeException e) {
            if (snapshot != null) {
                snapshot.close();
            }
            if (cleanupResults) {
                FileUtils.deleteQuietly(resultDir);
            }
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
                        log.warn("Execution [{}] send result: {} - {}", id, result.getStage(), result.getError());
                    } else {
                        log.info("Execution [{}] retry send result after error: {}", id, t.getMessage());
                    }
                    ResponseEntity<String> sent = executeSend(result, files, destination);
                    log.info("Execution [{}] result status sent, response HTTP {}", id, sent.getStatusCode());
                    return sent;
                },
                ctx -> {
                    log.error("Execution [{}] failed to send results: {}", id, ctx.getLastThrowable().getMessage());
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
