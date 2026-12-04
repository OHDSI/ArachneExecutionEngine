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

package com.odysseusinc.arachne.executionengine.execution.sql;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import com.odysseusinc.arachne.commons.types.DBMSType;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.auth.AuthEffects;
import com.odysseusinc.arachne.executionengine.execution.ExecutionService;
import com.odysseusinc.arachne.executionengine.execution.Overseer;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import com.odysseusinc.arachne.executionengine.util.SQLUtils;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.ohdsi.sql.SqlSplit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;



@Slf4j
@Service
public class SQLService implements ExecutionService {
    private static final List<DBMSType> SINGLE_STATEMENT_TYPES = Arrays.asList(DBMSType.ORACLE, DBMSType.BIGQUERY, DBMSType.SPARK);
    private static final PathMatcher SQL_MATCHER = FileSystems.getDefault().getPathMatcher("glob:**.sql");
    private final ThreadPoolTaskExecutor taskExecutor;
    private final ResultLimits resultLimits;
    private final SubmissionWorkspaces workspaces;
    private final int connectTimeout;
    private final int executionTimeout;
    private final int networkMillis;
    private final Semaphore loginSlots;
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(
            1, Thread.ofPlatform().daemon().name("sql-deadline").factory());

    public SQLService(@Qualifier("analysisTaskExecutor") ThreadPoolTaskExecutor taskExecutor, ResultLimits resultLimits,
                      SubmissionWorkspaces workspaces,
                      @Value("${runtime.sql.connect-timeout-seconds:30}") int connectTimeout,
                      @Value("${runtime.sql.execution-timeout-seconds:${runtime.timeOutSec:259200}}") int executionTimeout,
                      @Value("${runtime.sql.network-timeout-seconds:#{null}}") Integer networkTimeout) {
        int networkSeconds = networkTimeout == null ? executionTimeout : networkTimeout;
        if (connectTimeout <= 0 || executionTimeout <= 0 || networkSeconds <= 0) {
            throw new IllegalArgumentException("SQL timeouts must be positive");
        }
        this.taskExecutor = taskExecutor;
        this.resultLimits = resultLimits;
        this.workspaces = workspaces;
        this.connectTimeout = connectTimeout;
        this.executionTimeout = executionTimeout;
        networkMillis = (int) Math.min(Integer.MAX_VALUE, TimeUnit.SECONDS.toMillis(networkSeconds));
        // Reserve headroom for a late driver login without allowing abandoned logins to grow without bound.
        loginSlots = new Semaphore(Math.max(2, taskExecutor.getMaxPoolSize()));
        deadlines.setRemoveOnCancelPolicy(true);
    }

    @PreDestroy
    void shutdown() {
        deadlines.shutdown();
    }

    @Value("${csv.separator}")
    private char csvSeparator;

    @Override
    public String getExtension() {
        return "sql";
    }

    @Override
    public Overseer analyze(AnalysisSyncRequestDTO analysis, File dir, BiConsumer<String, String> callback, Integer updateInterval, AuthEffects auth) {
        Long id = analysis.getId();
        DataSourceUnsecuredDTO dataSource = analysis.getDataSource();
        RetainedStdout stdout = new RetainedStdout(resultLimits.maxStdoutChars());
        SqlJob job = new SqlJob(id, stdout, taskExecutor, deadlines, executionTimeout);
        job.submit(() -> execute(dir, callback, dataSource, id, stdout, job));
        log.info("Execution [{}] started in SQL Service", id);
        workspaces.supervise(dir, job);
        return job;
    }

    private ExecutionOutcome execute(File dir, BiConsumer<String, String> callback, DataSourceUnsecuredDTO dataSource, Long id,
                                     RetainedStdout stdout, SqlJob job) {
        try (Connection conn = job.connect(() -> SQLUtils.getConnectionWithAutoCommit(dataSource), loginSlots, connectTimeout)) {
            applyDriverTimeout(() -> conn.setNetworkTimeout(Thread::startVirtualThread, networkMillis));
            if (dataSource.getType() == DBMSType.SNOWFLAKE) {
                try (Statement setup = conn.createStatement()) {
                    configureStatement(job, setup);
                    setup.execute("ALTER SESSION SET MULTI_STATEMENT_COUNT = 0");
                } finally {
                    job.clearStatement();
                }
            }
            job.checkRunning();
            String name = conn.getMetaData().getDatabaseProductName();
            boolean singleStatement = SINGLE_STATEMENT_TYPES.contains(dataSource.getType());
            log.info("Execution [{}] connected to [{}], single statement: {}", id, name, singleStatement);

            List<File> files = AnalisysUtils.getDirectoryItemsFiltered(dir, SQL_MATCHER);
            log.info("Execution [{}] has {} files", id, files.size());
            SqlExecutor sqlExecutor = singleStatement ? new SingleStatementSqlExecutor() : new DefaultSqlExecutor();
            for (File sqlFile : files) {
                job.checkRunning();
                final String sqlFileName = sqlFile.getName();
                log.info("Execution [{}] processing file [{}]", id, sqlFileName);
                stdout.append("Executing [").append(sqlFileName).append("]\r\n");
                Function<Integer, String> naming = index -> sqlFile.getAbsolutePath() + ".result_" + index + ".csv";
                String file = FileUtils.readFileToString(sqlFile, StandardCharsets.UTF_8);
                try (Statement statement = conn.createStatement()) {
                    configureStatement(job, statement);
                    List<Path> resultFileList = sqlExecutor.runSql(job, statement, file, naming);
                    String names = resultFileList.stream().map(rf -> rf.getFileName().toString()).collect(Collectors.joining(", ", "[", "]"));
                    stdout.append("has completed correctly, result files: ").append(names);
                } catch (IOException ex) {
                    return error(id, callback, ex, stdout, "could not write SQL result: ");
                } catch (SQLException ex) {
                    job.jdbcFailure(ex);
                    job.checkRunning();
                    return error(id, callback, ex, stdout, "has failed executing query: " + ex.getMessage());
                } finally {
                    job.clearStatement();
                }
            }
            return new ExecutionOutcome(Stage.COMPLETED, null, stdout.toString());
        } catch (SQLException ex) {
            job.jdbcFailure(ex);
            if (job.isStopped()) {
                return new ExecutionOutcome(Stage.EXECUTE, "SQL execution stopped", stdout.toString());
            }
            String errorMessage = "Error getting connection to CDM: " + ex.getMessage();
            log.error(errorMessage);
            if (log.isDebugEnabled()) {
                log.debug("Stacktrace: ", ex);
            }
            stdout.append(errorMessage).append("\r\n");
            return new ExecutionOutcome(Stage.EXECUTE, "SQLException: " + ex.getMessage(), stdout.toString());
        } catch (Throwable t) {
            log.error("Execution [{}] error: {}", id, t.getMessage(), t);
            return new ExecutionOutcome(Stage.EXECUTE, "Error: " + t.getClass() + ":" + t.getMessage(), null);
        }
    }

    private ExecutionOutcome error(Long id, BiConsumer<String, String> callback, Exception e, RetainedStdout stdout, String pretext) {
        String error = e.getMessage();
        log.error("Execution [{}] FAILED: {}", id, error);
        if (log.isDebugEnabled()) {
            log.debug("Stacktrace: ", e);
        }
        String fullMsg = pretext + error;
        stdout.append(fullMsg);
        callback.accept(Stage.EXECUTE, stdout.toString());
        return new ExecutionOutcome(Stage.EXECUTE, fullMsg, stdout.toString());
    }

    private void configureStatement(SqlJob job, Statement statement) throws SQLException {
        job.track(statement);
        applyDriverTimeout(() -> statement.setQueryTimeout(executionTimeout));
        job.checkRunning();
    }

    @FunctionalInterface
    private interface JdbcSetting {
        void apply() throws SQLException;
    }

    private void applyDriverTimeout(JdbcSetting setting) throws SQLException {
        try {
            setting.apply();
        } catch (SQLFeatureNotSupportedException | UnsupportedOperationException | AbstractMethodError e) {
            log.debug("JDBC timeout setting unsupported; using the SQL execution deadline");
        } catch (SQLException e) {
            if (e.getSQLState() == null || !e.getSQLState().startsWith("0A")) {
                throw e;
            }
        }
    }

    private abstract class SqlExecutor {
        public abstract List<Path> runSql(SqlJob job, Statement statement, String sql, Function<Integer, String> fnResultName) throws SQLException, IOException;

        Path processResultSet(SqlJob job, Statement statement, String resultFileName) throws IOException, SQLException {
            Path resultFile = null;
            try (ResultSet resultSet = statement.getResultSet()) {
                if (resultSet != null) {
                    resultFile = Paths.get(resultFileName);
                    try (BufferedWriter out = new BufferedWriter(new FileWriter(resultFile.toFile(), true))) {
                        ResultSetMetaData metaData = resultSet.getMetaData();
                        int columnCount = metaData.getColumnCount();
                        for (int column = 1; column <= columnCount; column++) {
                            String columnLabel = metaData.getColumnLabel(column);
                            out.append(columnLabel);
                            if (column < columnCount) {
                                out.append(csvSeparator);
                            }
                        }
                        out.append("\r\n");
                        while (resultSet.next()) {
                            job.checkRunning();
                            for (int ii = 1; ii <= columnCount; ii++) {
                                Object object = resultSet.getObject(ii);
                                out.write(String.valueOf(object));
                                if (ii < columnCount) {
                                    out.write(csvSeparator);
                                }
                            }
                            out.write("\r\n");
                        }
                    }
                }
            }
            return resultFile;
        }
    }

    private class DefaultSqlExecutor extends SqlExecutor {
        @Override
        public List<Path> runSql(SqlJob job, Statement statement, String sql, Function<Integer, String> fnResultName)
                throws SQLException, IOException {
            List<Path> files = new ArrayList<>();
            boolean hasResultSet = statement.execute(sql);
            int index = 0;
            while (hasResultSet || statement.getUpdateCount() != -1) {
                job.checkRunning();
                if (hasResultSet) {
                    Path file = processResultSet(job, statement, fnResultName.apply(index));
                    if (file != null) {
                        files.add(file);
                    }
                }
                hasResultSet = statement.getMoreResults();
                index++;
            }
            return files;
        }
    }

    private class SingleStatementSqlExecutor extends SqlExecutor {
        @Override
        public List<Path> runSql(SqlJob job, Statement statement, String sql, Function<Integer, String> fnResultName)
                throws SQLException, IOException {
            List<Path> files = new ArrayList<>();
            String[] parts = SqlSplit.splitSql(sql);
            for (int i = 0; i < parts.length; i++) {
                job.checkRunning();
                statement.execute(parts[i]);
                Path file = processResultSet(job, statement, fnResultName.apply(i));
                if (file != null) {
                    files.add(file);
                }
            }
            return files;
        }
    }
}
