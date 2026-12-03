package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.commons.types.DBMSType;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;

class SQLUtilsTest {
    @ParameterizedTest
    @ValueSource(strings = {"jdbc:spark:", "jdbc:databricks:"})
    void preservesDatabricksHostPathAndConnectionProperties(String scheme) throws SQLException {
        String address = "//spark.example:443;httpPath=/sql/spark;AuthMech=3;UID=token;PWD=spark-test";
        DataSourceUnsecuredDTO source = new DataSourceUnsecuredDTO();
        source.setType(DBMSType.SPARK);
        source.setConnectionString(scheme + address);
        try (var drivers = mockStatic(DriverManager.class)) {
            SQLUtils.getConnectionWithAutoCommit(source);
            drivers.verify(() -> DriverManager.getConnection("jdbc:databricks:" + address, new Properties()));
        }
    }

    @Test
    void connectionFailureExposesOnlyStructuredDiagnostics() {
        var source = new DataSourceUnsecuredDTO();
        source.setType(DBMSType.POSTGRESQL);
        source.setConnectionString("jdbc:postgresql://localhost/test?token=fixture-secret");
        SQLException driverFailure = new SQLException(source.getConnectionString(), "08001", 42);
        try (var drivers = mockStatic(DriverManager.class)) {
            drivers.when(() -> DriverManager.getConnection(source.getConnectionString(), new Properties()))
                    .thenThrow(driverFailure);

            SQLException error = assertThrows(SQLException.class, () -> SQLUtils.getConnectionWithAutoCommit(source));
            assertThat(error.getMessage()).contains("POSTGRESQL", "08001").doesNotContain("jdbc:", "fixture-secret");
            assertThat(error.getCause()).isNull();
            assertThat(error.getErrorCode()).isEqualTo(42);
        }
    }

    @Test
    void passesOnlyConnectionScopedSnowflakeSettingsAtLogin() throws SQLException {
        DataSourceUnsecuredDTO source = new DataSourceUnsecuredDTO();
        source.setType(DBMSType.SNOWFLAKE);
        source.setConnectionString("jdbc:snowflake://example.snowflakecomputing.com");
        Properties expected = new Properties();
        expected.setProperty("CLIENT_RESULT_COLUMN_CASE_INSENSITIVE", "true");
        try (var drivers = mockStatic(DriverManager.class)) {
            SQLUtils.getConnectionWithAutoCommit(source);
            drivers.verify(() -> DriverManager.getConnection(source.getConnectionString(), expected));
        }
    }
}
