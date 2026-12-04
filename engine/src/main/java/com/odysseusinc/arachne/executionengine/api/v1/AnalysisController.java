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

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestStatusDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisResultDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.EngineStatus;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.execution.AnalysisService;
import com.odysseusinc.arachne.executionengine.execution.CallbackService;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.validation.Valid;
import java.io.File;
import java.io.PrintWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

import static com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO.NOT_RECOGNIZED;


@Slf4j
@RestController
@Api
@RequestMapping(value = AnalysisController.REST_API_MAIN)
public class AnalysisController {
    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_MAIN = "/api/v1";
    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_ANALYZE = "/analyze";
    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_METRICS = "/metrics";

    public static final String REST_API_THREAD = "/thread";

    private final AnalysisService analysisService;
    private final CallbackService callbackService;
    private final ThreadPoolTaskExecutor threadPoolExecutor;

    private final UploadArchiveLimits archiveLimits;
    private final SynchronousResultFiles synchronousResults;

    @Value("${analysis.dir:/etc/executions}")
    private String analysisParentDir;

    @Autowired
    public AnalysisController(AnalysisService analysisService, CallbackService callbackService,
                              ThreadPoolTaskExecutor threadPoolExecutor, UploadArchiveLimits archiveLimits,
                              SynchronousResultFiles synchronousResults) {

        this.archiveLimits = archiveLimits;
        this.synchronousResults = synchronousResults;
        this.analysisService = analysisService;
        this.callbackService = callbackService;
        this.threadPoolExecutor = threadPoolExecutor;
    }

    private static void validateAuthentication(AnalysisSyncRequestDTO request) {
        if (request.getDataSource() != null && Boolean.TRUE.equals(request.getDataSource().getUseKerberos())) {
            throw new UnsupportedKerberosException();
        }
    }

    private static class UnsupportedKerberosException extends RuntimeException {
    }

    @ExceptionHandler(UnsupportedKerberosException.class)
    public ProblemDetail unsupportedKerberos() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "The execution engine no longer supports Kerberos authentication.");
    }

    @ExceptionHandler(CallbackService.InvalidCallbackDestination.class)
    public ProblemDetail invalidCallback(CallbackService.InvalidCallbackDestination e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ApiOperation(value = "Status for analysis")
    @GetMapping(value = "/status", produces = MediaType.APPLICATION_JSON_VALUE)
    public EngineStatus status(@RequestParam(value = "id", required = false) List<Long> ids) {
        return analysisService.getStatus(ids);
    }

    @ApiOperation(value = "Files for analysis")
    @RequestMapping(value = REST_API_ANALYZE,
            method = RequestMethod.POST,
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )

    public AnalysisRequestStatusDTO analyze(
            @RequestPart("analysisRequest") @Valid AnalysisRequestDTO analysisRequest,
            @RequestPart("file") List<MultipartFile> files,
            @RequestHeader(value = "arachne-compressed", defaultValue = "false") Boolean compressed,
            @RequestHeader(value = "arachne-waiting-compressed-result", defaultValue = "false") Boolean waitCompressedResult,
            @RequestHeader(value = "arachne-attach-cdm-metadata", defaultValue = "true") Boolean attachCdmMetadata,
            @RequestHeader(value = "arachne-result-chunk-size-mb", defaultValue = "10485760") Long chunkSize
    ) throws IOException {

        validateAuthentication(analysisRequest);
        Long id = analysisRequest.getId();
        callbackService.validateCallbacks(analysisRequest);
        try {
            log.info("Request [{}] received", id);
            File analysisDir = AnalisysUtils.extractFiles(files, analysisParentDir, compressed, archiveLimits);
            Integer extracted = Optional.ofNullable(analysisDir.list()).map(dir -> dir.length).orElse(-1);
            log.info("Request [{}] extracted {} files to [{}]", id, extracted, analysisDir.getAbsolutePath());
            AnalysisRequestStatusDTO result = analysisService.analyze(analysisRequest, analysisDir, waitCompressedResult, attachCdmMetadata, chunkSize);
            log.info("Request [{}] of type [{}] accepted into processing", id, result.getType());
            return result;
        } catch (IOException e) {
            log.info("Request [{}] NOT accepted due to [{}]: {}", id, e.getClass().getName(), e.getMessage());
            AnalysisResultDTO result = analysisService.buildResult(analysisRequest, null, e);
            callbackService.sendResults(result, null, analysisRequest.getResultCallback(), analysisRequest.getCallbackPassword());
            log.info("Request [{}] completed: negative callback sent", id);
            throw e;
        }
    }

    @ApiOperation(value = "Execute analysis synchronously")
    @RequestMapping(value = "/analyze/sync",
            method = RequestMethod.POST,
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    public ResponseEntity<MultiValueMap<String, Object>> analyzeSync(
            @RequestPart("analysisRequest") AnalysisSyncRequestDTO analysisRequest,
            @RequestPart("file") List<MultipartFile> files
    ) throws IOException {

        validateAuthentication(analysisRequest);
        Long id = analysisRequest.getId();
        log.info("Started processing request for synchronous analysis ID = {}", id);
        final File analysisDir = AnalisysUtils.extractFiles(files, analysisParentDir, false);
        log.info("Extracted files for synchronous analysis ID = {}", id);

        PrintWriter stdout = new PrintWriter(Files.newBufferedWriter(synchronousResults.stdout()));
        AnalysisRequestStatusDTO status;
        try (stdout) {
            // Callbacks can run on a worker thread. Capture the writer on the request thread.
            status = executeSync(analysisRequest, analysisDir, (stage, delta) -> stdout.printf("%s\r\n", delta));
        }
        if (stdout.checkError()) {
            throw new IOException("Unable to write the synchronous stdout part");
        }

        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        HttpHeaders fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        for (File file : synchronousResults.collect(analysisDir.toPath(), analysisRequest.getResultExclusions())) {
            parts.add("file", new HttpEntity<>(new FileSystemResource(file), fileHeaders));
        }
        HttpHeaders stdoutHeaders = new HttpHeaders();
        stdoutHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        stdoutHeaders.setContentDisposition(ContentDisposition.formData().name("stdout").filename("stdout.txt").build());
        parts.add("stdout", new HttpEntity<>(new FileSystemResource(synchronousResults.stdout()), stdoutHeaders));
        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        parts.add("status", new HttpEntity<>(status, jsonHeaders));
        return ResponseEntity.ok(parts);
    }

    private AnalysisRequestStatusDTO executeSync(AnalysisSyncRequestDTO request, File directory,
                                                  BiConsumer<String, String> callback) {
        long startTime = System.currentTimeMillis();
        Long id = request.getId();
        try {
            return analysisService.analyze(request, directory, false, callback, 100).map(overseer -> {
                overseer.getResult().join();
                long elapsedTime = System.currentTimeMillis() - startTime;
                log.info("Execution of synchronous analysis ID = {} took: {} sec", id, elapsedTime / 1000);
                return new AnalysisRequestStatusDTO(id, overseer.getType(), overseer.getEnvironment());
            }).orElseGet(() -> new AnalysisRequestStatusDTO(id, NOT_RECOGNIZED, null));
        } catch (Throwable e) {
            log.info("Execution [{}] init failed: ", id, e);
            return new AnalysisRequestStatusDTO(id, NOT_RECOGNIZED, ExceptionUtils.getStackTrace(e));
        }
    }

    @ApiOperation(value = "Abort running analysis job")
    @PostMapping(value = "/abort/{id}")
    public ResponseEntity<AnalysisResultDTO> cancel(
            @PathVariable("id") String analysisId
    ) {
        Long id = Long.parseLong(analysisId);
        return analysisService.abort(id).map(ResponseEntity::ok).orElseGet(() ->
                ResponseEntity.notFound().build()
        );
    }

    @ApiOperation(value = "Prometheus compatible metrics")
    @RequestMapping(value = REST_API_METRICS,
            method = RequestMethod.GET,
            produces = MediaType.TEXT_PLAIN_VALUE
    )
    public String metrics() {

        int busy = analysisService.activeTasks();
        return "busy " + busy;
    }

    @RequestMapping(value = REST_API_THREAD, method = RequestMethod.GET, produces = MediaType.TEXT_PLAIN_VALUE)
    public String thread() {

        StringBuilder result = new StringBuilder();
        result.append("Queue: ").append(threadPoolExecutor.getThreadPoolExecutor().getQueue().size()).append("\n");
        result.append("Core pool size: ").append(threadPoolExecutor.getCorePoolSize()).append("\n");
        result.append("Pool size: ").append(threadPoolExecutor.getPoolSize()).append("\n");
        result.append("Max pool size: ").append(threadPoolExecutor.getMaxPoolSize()).append("\n");
        result.append("Active: ").append(threadPoolExecutor.getActiveCount()).append("\n");
        result.append("Task completed: ").append(threadPoolExecutor.getThreadPoolExecutor().getCompletedTaskCount()).append("\n");
        return result.toString();
    }
}
