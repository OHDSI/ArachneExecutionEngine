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
 * Created: May 12, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.commons.types.DBMSType;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

@Slf4j
public class SQLUtils {

    public static Connection getConnection(DataSourceUnsecuredDTO dataSource) throws SQLException {

        Connection conn = getConnectionWithAutoCommit(dataSource);
        if (!dataSource.getType().equals(DBMSType.BIGQUERY) && !dataSource.getType().equals(DBMSType.SPARK)) {
            conn.setAutoCommit(Boolean.FALSE);
        }

        return conn;
    }

    public static Connection getConnectionWithAutoCommit(DataSourceUnsecuredDTO dataSource) throws SQLException {

        String user = dataSource.getUsername();
        String password = dataSource.getPassword();
        String url = dataSource.getConnectionString();
        log.debug("Opening JDBC connection for {}", dataSource.getType());

        Properties info = new Properties();
        if (user != null) {
            info.put("user", user);
        }
        if (password != null) {
            info.put("password", password);
        }
        if (dataSource.getType().equals(DBMSType.SNOWFLAKE)) {
            info.put("CLIENT_RESULT_COLUMN_CASE_INSENSITIVE", "true");
        }

        if (dataSource.getType() == DBMSType.SPARK && url.startsWith("jdbc:spark:")) {
            url = "jdbc:databricks:" + url.substring("jdbc:spark:".length());
        }

        try {
            return DriverManager.getConnection(url, info);
        } catch (SQLException e) {
            // Callers include connection errors in logs and results. Driver messages may contain credentials.
            String state = e.getSQLState();
            String safeState = state != null && state.matches("[A-Z0-9]{5}") ? state : null;
            String message = "Could not connect to " + dataSource.getType() + " (vendor code " + e.getErrorCode()
                    + (safeState == null ? "" : ", SQLState " + safeState) + ")";
            throw new SQLException(message, safeState, e.getErrorCode());
        } catch (RuntimeException e) {
            throw new SQLException("Could not connect to " + dataSource.getType() + " (" + e.getClass().getSimpleName() + ")");
        }
    }
}
