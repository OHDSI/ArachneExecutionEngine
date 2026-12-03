package com.odysseusinc.arachne.executionengine.model.descriptor.r.rEnv;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import com.odysseusinc.arachne.executionengine.model.descriptor.ParseStrategy;
import com.odysseusinc.arachne.executionengine.model.descriptor.r.RExecutionRuntime;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.InputStream;
import java.util.Optional;

@Slf4j
public class REnvParseStrategy implements ParseStrategy {
    private static final String RENV_LOCK = "renv.lock";
    private final JsonMapper mapper = JsonMapper.builderWithJackson2Defaults().build();

    @SuppressWarnings("OptionalAssignedToNull")
    @Override
    public Optional<RExecutionRuntime> apply(String name, InputStream is) {
        if (name.equals(RENV_LOCK) || name.endsWith(File.separator + RENV_LOCK)) {
            try {
                REnvLock lock = mapper.readValue(is, REnvLock.class);
                return Optional.of(RExecutionRuntime.fromREnvLock(lock));
            } catch (JacksonException e) {
                log.warn("Error parsing [{}] as renv.lock: {}", name, e.getMessage());
                return Optional.empty();
            }
        } else {
            return null;
        }
    }
}
