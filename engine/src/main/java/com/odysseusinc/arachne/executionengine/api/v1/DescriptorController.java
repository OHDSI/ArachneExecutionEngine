package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.execution_engine_common.descriptor.dto.RuntimeEnvironmentDescriptorsDTO;
import com.odysseusinc.arachne.execution_engine_common.descriptor.dto.TarballEnvironmentDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.EngineStatus.Environments;
import com.odysseusinc.arachne.executionengine.execution.r.RRuntime;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Api
@RequestMapping(value = DescriptorController.REST_API_MAIN)
public class DescriptorController {

    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_MAIN = "/api/v1";
    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_DESCRIPTORS = "/descriptors";
    @SuppressWarnings("WeakerAccess")
    public static final String REST_API_DESCRIPTOR = "/descriptors/{id}";

    @Autowired
    private RRuntime runtime;

    @Value("${docker.enable:false}")
    private boolean useDocker;

    @ApiOperation(value = "Runtimes for analysis")
    @RequestMapping(value = REST_API_DESCRIPTORS, method = RequestMethod.GET)
    public RuntimeEnvironmentDescriptorsDTO getDescriptors() {
        return descriptors(null);
    }

    @ApiOperation(value = "Runtimes with identifier for analysis")
    @RequestMapping(value = REST_API_DESCRIPTOR, method = RequestMethod.GET)
    public RuntimeEnvironmentDescriptorsDTO getDescriptors(@PathVariable String id) {
        return descriptors(id);
    }

    private RuntimeEnvironmentDescriptorsDTO descriptors(String id) {
        Environments environments = runtime.getEnvironments();
        List<TarballEnvironmentDTO> tarballs = environments.getTarball();
        if (id != null) {
            tarballs = tarballs.stream().filter(descriptor -> id.equals(descriptor.getId())).toList();
        }
        return new RuntimeEnvironmentDescriptorsDTO(useDocker && environments.getLocal().isEmpty(), tarballs);
    }
}
