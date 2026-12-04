package com.odysseusinc.arachne.executionengine.execution.r;

import com.google.common.util.concurrent.UncheckedExecutionException;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.executionengine.auth.AuthEffects;
import com.odysseusinc.arachne.executionengine.auth.AuthEffects.AddEnvironmentVariables;
import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import com.odysseusinc.arachne.executionengine.execution.DriverLocations;
import com.odysseusinc.arachne.executionengine.execution.Overseer;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import com.odysseusinc.arachne.executionengine.util.SQLUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;

@Slf4j
public abstract class RService {
    protected static final String EXECUTION_COMMAND = "Rscript";

    private static final String RUNTIME_ENV_DATA_SOURCE_NAME = "DATA_SOURCE_NAME";
    private static final String RUNTIME_ENV_DBMS_USERNAME = "DBMS_USERNAME";
    private static final String RUNTIME_ENV_DBMS_PASSWORD = "DBMS_PASSWORD";
    private static final String RUNTIME_ENV_DBMS_TYPE = "DBMS_TYPE";
    private static final String RUNTIME_ENV_CONNECTION_STRING = "CONNECTION_STRING";
    private static final String RUNTIME_ENV_DBMS_SCHEMA = "DBMS_SCHEMA";
    private static final String RUNTIME_ENV_TARGET_SCHEMA = "TARGET_SCHEMA";
    private static final String RUNTIME_ENV_RESULT_SCHEMA = "RESULT_SCHEMA";
    private static final String RUNTIME_ENV_COHORT_TARGET_TABLE = "COHORT_TARGET_TABLE";
    private static final String RUNTIME_ENV_PATH_KEY = "PATH";
    private static final String RUNTIME_ENV_PATH_VALUE = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    private static final String RUNTIME_ENV_HOME_KEY = "HOME";
    private static final String RUNTIME_ENV_HOME_VALUE = "/root";
    private static final String RUNTIME_ENV_HOSTNAME_KEY = "HOSTNAME";
    private static final String RUNTIME_ENV_HOSTNAME_VALUE = "moby";
    private static final String RUNTIME_ENV_LANG_KEY = "LANG";
    private static final String RUNTIME_ENV_LANG_VALUE = "en_US.UTF-8";
    private static final String RUNTIME_ENV_LC_ALL_KEY = "LC_ALL";
    private static final String RUNTIME_ENV_LC_ALL_VALUE = "en_US.UTF-8";
    private static final String RUNTIME_ENV_DRIVER_PATH = "JDBC_DRIVER_PATH";
    @Autowired
    protected ResultLimits resultLimits;
    @Autowired
    protected SubmissionWorkspaces workspaces;

    @Value("${runtime.killTimeoutSec:30}")
    protected int killTimeoutSec;
    @Value("${runtime.timeOutSec}")
    protected int runtimeTimeOutSec;

    @Autowired
    private DriverLocations drivers;

    private static String sanitizeFilename(String filename) {
        return Objects.requireNonNull(filename).replaceAll("[<>:\"/\\\\|?*\\u0000]", "");
    }

    public Overseer analyze(AnalysisSyncRequestDTO analysis, File analysisDir, BiConsumer<String, String> callback, Integer updateInterval, AuthEffects auth) {
        Long id = analysis.getId();
        DataSourceUnsecuredDTO dataSource = analysis.getDataSource();

        log.info("Execution [{}] checking connection to [{}]", id, dataSource.getType());
        try (Connection conn = SQLUtils.getConnectionWithAutoCommit(dataSource)) {
            String name = conn.getMetaData().getDatabaseProductName();
            log.info("Execution [{}] connection verified, engine: [{}]", id, name);
        } catch (SQLException | UncheckedExecutionException e) {
            log.info("Execution [{}] connection verification failed [{}]", id, e.getClass().getSimpleName());
        }

        Map<String, String> env = buildRuntimeEnvVariables(analysis.getDataSource(), auth, analysis.getParameters());

        Overseer overseer = analyze(analysis, analysisDir, updateInterval, env, callback);

        log.info("Execution [{}] started in R Runtime Service", analysis.getId());
        return overseer;
    }

    protected abstract Overseer analyze(AnalysisSyncRequestDTO analysis, File analysisDir, Integer updateInterval, Map<String, String> env, BiConsumer<String, String> callback);

    private Map<String, String> buildRuntimeEnvVariables(DataSourceUnsecuredDTO dataSource, AuthEffects auth, Map<String, String> extraEnv) {
        Map<String, String> environment = new HashMap<>(runtimeDefaults());
        environment.put(RUNTIME_ENV_DATA_SOURCE_NAME, RService.sanitizeFilename(dataSource.getName()));
        environment.put(RUNTIME_ENV_DBMS_USERNAME, dataSource.getUsername());
        environment.put(RUNTIME_ENV_DBMS_PASSWORD, dataSource.getPassword());
        environment.put(RUNTIME_ENV_DBMS_TYPE, dataSource.getType().getOhdsiDB());
        environment.put(RUNTIME_ENV_CONNECTION_STRING, dataSource.getConnectionString());
        environment.put(RUNTIME_ENV_DBMS_SCHEMA, dataSource.getCdmSchema());
        environment.put(RUNTIME_ENV_TARGET_SCHEMA, dataSource.getTargetSchema());
        environment.put(RUNTIME_ENV_RESULT_SCHEMA, dataSource.getResultSchema());
        environment.put(RUNTIME_ENV_COHORT_TARGET_TABLE, dataSource.getCohortTargetTable());
        environment.put(RUNTIME_ENV_DRIVER_PATH, drivers.getPath(dataSource.getType()));
        Optional.ofNullable(extraEnv).ifPresent(environment::putAll);
        if (auth instanceof AddEnvironmentVariables) {
            // TODO Abstraction failure: While RService doesn't contain any hardcode is specific to auth type, jail.sh script does.
            //  Instead of having hardcoded list of files in jail.sh, it should be provided by the effect and processed uniformly in jail.sh.
            //  Also, consuming this effect is not required for Docker and should be moved down to TarballRService.
            environment.putAll(((AddEnvironmentVariables) auth).getEnvVars());
        }

        environment.values().removeIf(Objects::isNull);
        return environment;
    }

    protected Map<String, String> runtimeDefaults() {
        return Map.of(RUNTIME_ENV_PATH_KEY, RUNTIME_ENV_PATH_VALUE,
                RUNTIME_ENV_HOME_KEY, getUserHome(),
                RUNTIME_ENV_HOSTNAME_KEY, RUNTIME_ENV_HOSTNAME_VALUE,
                RUNTIME_ENV_LANG_KEY, RUNTIME_ENV_LANG_VALUE,
                RUNTIME_ENV_LC_ALL_KEY, RUNTIME_ENV_LC_ALL_VALUE);
    }

    private String getUserHome() {
        String userHome = System.getProperty("user.home");
        return StringUtils.defaultString(userHome, RUNTIME_ENV_HOME_VALUE);
    }

}
