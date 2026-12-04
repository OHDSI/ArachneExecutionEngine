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

package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.executionengine.config.runtimeservice.RIsolatedRuntimeProperties;
import com.odysseusinc.arachne.executionengine.execution.Overseer;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import com.odysseusinc.arachne.executionengine.model.descriptor.Descriptor;
import com.odysseusinc.arachne.executionengine.model.descriptor.DescriptorBundle;
import com.odysseusinc.arachne.executionengine.model.descriptor.ExecutionRuntime;
import com.odysseusinc.arachne.executionengine.model.descriptor.r.RDependency;
import com.odysseusinc.arachne.executionengine.model.descriptor.r.RExecutionRuntime;
import com.odysseusinc.arachne.executionengine.service.DescriptorService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;


@Service
@EnableConfigurationProperties(TarballResourceLimits.class)
@ConditionalOnProperty(name = "runtime.local", havingValue = "false", matchIfMissing = true)
@Slf4j
public class TarballRService extends RService {

    private static final String RUNTIME_ANALYSIS_ID = "ANALYSIS_ID";

    private static final String LAUNCHER_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    private static final Set<String> WORKER_VARIABLES = Set.of("ANALYSIS_ID", "DATA_SOURCE_NAME",
            "DBMS_USERNAME", "DBMS_PASSWORD", "DBMS_TYPE", "CONNECTION_STRING", "DBMS_SCHEMA",
            "TARGET_SCHEMA", "RESULT_SCHEMA", "COHORT_TARGET_TABLE", "JDBC_DRIVER_PATH", "IMPALA_DRIVER_PATH",
            "BQ_KEYFILE");

    @Autowired
    private TarballResourceLimits resources;

    @Autowired
    private DescriptorService descriptorService;

    @Autowired
    private ResourceLoader resourceLoader;

    @Autowired
    private RIsolatedRuntimeProperties rIsolatedRuntimeProps;

    @Override
    protected Overseer analyze(AnalysisSyncRequestDTO analysis, File file, Integer updateInterval, Map<String, String> envp, BiConsumer<String, String> callback) {
        DescriptorBundle descriptorBundle = descriptorService.getDescriptorBundle(
                file, analysis.getId(), analysis.getRequestedDescriptorId()
        );
        Long id = analysis.getId();
        String executableFileName = analysis.getExecutableFileName();

        File jailFile = new File(rIsolatedRuntimeProps.getJailSh());
        boolean externalJail = jailFile.isFile();
        File runFile = null;
        TarballQuotaProbe probe = null;
        TarballCgroup group = null;
        try {
            Instant started = Instant.now();
            runFile = externalJail ? jailFile : extractToTempFile(resourceLoader, "classpath:/jail.sh", "ee", ".sh");
            log.info("Execution [{}] initializing jail [{}]", id, runFile.getAbsolutePath());
            prepareEnvironmentInfoFile(file, descriptorBundle.getDescriptor());
            envp.put(RUNTIME_ANALYSIS_ID, id.toString());
            byte[] workerEnvironment = encodeWorkerEnvironment(envp);
            String[] command = buildRuntimeCommand(runFile, file, executableFileName, descriptorBundle.getPath());
            String bootstrap = resourceLoader.getResource("classpath:/tarball-worker.sh")
                    .getContentAsString(StandardCharsets.UTF_8);
            ProcessBuilder pb = new ProcessBuilder(ArrayUtils.add(command, bootstrap)).directory(file).redirectErrorStream(true);
            probe = workspaces.quotasEnabled() ? new TarballQuotaProbe(file.toPath()) : null;
            prepareRprofile(file, probe);
            group = resources.createGroup();
            group.attach(pb);
            log.info("Execution [{}] starting tarball launcher [{}]", id, runFile);
            Process process = startLauncher(pb, workerEnvironment);
            String descriptorId = descriptorBundle.getDescriptor().getId();
            Overseer job = new TarballROverseer(
                    id, process, runtimeTimeOutSec, callback, updateInterval, started, descriptorId, killTimeoutSec, new RetainedStdout(resultLimits.maxStdoutChars())
            );
            // Removing the extracted runtime frees blocks and inodes on the job's quota volume.
            workspaces.supervise(file, job);
            TarballCgroup jobGroup = group;
            TarballQuotaProbe jobProbe = probe;
            File temporaryScript = externalJail ? null : runFile;
            return job.whenComplete((outcome, throwable) -> {
                try (jobProbe) {
                    if (jobProbe != null) {
                        jobProbe.apply(outcome);
                    }
                    jobGroup.finish(outcome, killTimeoutSec);
                    cleanupEnv(file, externalJail, outcome);
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot release tarball R cgroup", e);
                } finally {
                    FileUtils.deleteQuietly(temporaryScript);
                }
            });
        } catch (IOException | RuntimeException e) {
            if (probe != null) {
                probe.close();
            }
            if (!externalJail) {
                FileUtils.deleteQuietly(runFile);
            }
            if (group != null) {
                try {
                    group.finish(null, killTimeoutSec);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw new IllegalStateException("Cannot launch tarball R: " + e.getMessage(), e);
        }
    }

    static byte[] encodeWorkerEnvironment(Map<String, String> environment) {
        var bytes = new ByteArrayOutputStream();
        for (String name : WORKER_VARIABLES) {
            String value = environment.get(name);
            if (value != null) {
                if (value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("NUL in tarball environment variable " + name);
                }
                bytes.writeBytes((name + "=" + value).getBytes(StandardCharsets.UTF_8));
                bytes.write(0);
            }
        }
        bytes.write(0); // End marker distinguishes a complete payload from an interrupted write.
        return bytes.toByteArray();
    }

    static Process startLauncher(ProcessBuilder launcher, byte[] workerEnvironment) throws IOException {
        launcher.environment().clear();
        launcher.environment().put("PATH", LAUNCHER_PATH);
        launcher.environment().put("LANG", "C");
        Process process = launcher.start();
        // Extraction can take minutes. Keep the job cancellable while the worker waits to read stdin.
        Thread.startVirtualThread(() -> {
            try (var input = process.getOutputStream()) {
                input.write(workerEnvironment);
            } catch (IOException e) {
                log.debug("Tarball launcher closed its environment pipe");
            }
        });
        return process;
    }

    private void prepareEnvironmentInfoFile(File workDir, Descriptor descriptor) {
        final String lineDelimiter = StringUtils.repeat("-", 32);
        try (FileWriter fw = new FileWriter(new File(workDir, "environment.txt")); PrintWriter pw = new PrintWriter(fw)) {
            pw.printf("Analysis Runtime Environment is %s(%s):[%s]\n", descriptor.getBundleName(), descriptor.getLabel(), descriptor.getId());
            if (descriptor.getOsLibraries() != null && !descriptor.getOsLibraries().isEmpty()) {
                pw.println(lineDelimiter);
                pw.println("Operating System Libraries:");
                pw.println(lineDelimiter);
                descriptor.getOsLibraries().forEach(pw::println);
            }
            List<ExecutionRuntime> runtimes = descriptor.getExecutionRuntimes();
            if (runtimes != null) {
                for (ExecutionRuntime runtime : runtimes) {
                    if (runtime instanceof RExecutionRuntime) {
                        pw.println(lineDelimiter);
                        pw.println("R Execution Runtime Libraries:");
                        pw.println(lineDelimiter);
                        RExecutionRuntime rRuntime = (RExecutionRuntime) runtime;
                        for (RDependency rDependency : rRuntime.getDependencies()) {
                            pw.println(Stream.of(
                                            rDependency.getName(),
                                            rDependency.getVersion(),
                                            rDependency.getOwner(),
                                            rDependency.getDependencySourceType())
                                    .filter(Objects::nonNull)
                                    .map(Objects::toString)
                                    .collect(Collectors.joining(" ")));
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.error("Failed to write environment info file", e);
        }
    }

    private void prepareRprofile(File workDir, TarballQuotaProbe probe) throws IOException {
        String profile = resourceLoader.getResource("classpath:/Rprofile").getContentAsString(StandardCharsets.UTF_8);
        if (probe != null) {
            String quotaProfile = resourceLoader.getResource("classpath:/tarball-quota.R")
                    .getContentAsString(StandardCharsets.UTF_8);
            profile = quotaProfile.replace("@quotaMarker@", probe.filename()) + "\n" + profile;
        }
        Files.writeString(workDir.toPath().resolve(".Rprofile"), profile);
    }

    private void cleanupEnv(File directory, boolean externalJail, ExecutionOutcome outcome) {
        File temporaryScript = null;
        try {
            if (!externalJail) {
                // All per-job mounts are gone once the launcher exits its private namespace.
                runCleanup(new ProcessBuilder("sudo", "rm", "-rf", "--one-file-system", "--",
                        directory.getAbsolutePath() + ".runtime"));
            }

            File script = new File(rIsolatedRuntimeProps.getCleanupSh());
            if (!script.isFile()) {
                if (!externalJail) {
                    return;
                }
                temporaryScript = extractToTempFile(resourceLoader, "classpath:/cleanup.sh", "ee", ".sh");
                script = temporaryScript;
            }
            runCleanup(new ProcessBuilder(ArrayUtils.addAll(rIsolatedRuntimeProps.getRunCmd(),
                    script.getAbsolutePath(), directory.getAbsolutePath())));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed to clean up tarball environment [{}]", directory, e);
            if (outcome != null && !SubmissionWorkspaces.workspaceFailure(outcome)) {
                outcome.setError(StringUtils.joinWith("; ", StringUtils.defaultIfBlank(outcome.getError(),
                        "Tarball cleanup failed"), e.toString()));
            }
        } finally {
            FileUtils.deleteQuietly(temporaryScript);
        }
    }

    private static void runCleanup(ProcessBuilder builder) throws IOException, InterruptedException {
        Process process = builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        process.getOutputStream().close();
        int status = process.waitFor();
        if (status != 0) {
            throw new IOException("Cleanup exited with status " + status);
        }
    }

    private String[] buildRuntimeCommand(File runFile, File workingDir, String fileName, String bundlePath)
            throws FileNotFoundException {

        if (!workingDir.exists()) {
            throw new FileNotFoundException("Working directory with name" + workingDir.getAbsolutePath() + "is not exists");
        }
        File file = Paths.get(workingDir.getAbsolutePath(), fileName).toFile();
        if (file.isDirectory()) {
            throw new FileNotFoundException("file '" + fileName + "' must be a regular file");
        }
        if (!file.exists()) {
            throw new FileNotFoundException("file '"
                    + fileName + "' is not exists in directory '" + workingDir.getAbsolutePath() + "'");
        }
        return ArrayUtils.addAll(rIsolatedRuntimeProps.getRunCmd(), runFile.getAbsolutePath(), workingDir.getAbsolutePath(), fileName, bundlePath);
    }

    @SuppressWarnings("SameParameterValue")
    private static File extractToTempFile(ResourceLoader loader, String resourceName, String prefix, String suffix) throws IOException {
        File runFile = Files.createTempFile(prefix, suffix).toFile();
        try (InputStream in = loader.getResource(resourceName).getInputStream()) {
            FileUtils.copyToFile(in, runFile);
        }
        return runFile;
    }
}
