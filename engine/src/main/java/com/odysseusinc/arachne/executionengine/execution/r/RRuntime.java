package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.EngineStatus.Environments;
import com.odysseusinc.arachne.executionengine.execution.ExecutionService;

public interface RRuntime extends ExecutionService {
    @Override
    default String getExtension() {
        return "r";
    }

    Environments getEnvironments();
}
