package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Each permit covers collection, optional compression and delivery of a single job. */
@Component
public final class ResultSnapshots {
    private final Semaphore slots;
    private final ResultLimits limits;

    private final ResultStaging staging;

    public ResultSnapshots(ResultLimits limits, ResultStaging staging) {
        this.staging = staging;
        slots = new Semaphore(limits.maxConcurrentSnapshots());
        this.limits = limits;
    }

    public ResultFiles collect(Path job, String exclusions, long stdoutBytes) throws IOException {
        long maxBytes = limits.maxSize().toBytes();
        if (stdoutBytes > maxBytes) {
            throw sizeExceeded();
        }
        if (!slots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "All result snapshot slots are in use");
        }
        try {
            var lease = staging.open(job);
            try {
                return ResultFiles.collect(job, exclusions, maxBytes - stdoutBytes, limits, lease, slots::release);
            } catch (IOException | RuntimeException | Error failure) {
                lease.close();
                throw failure;
            }
        } catch (IOException | RuntimeException | Error failure) {
            slots.release();
            throw failure;
        }
    }

    static ResponseStatusException sizeExceeded() {
        return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Total analysis result size limit exceeded");
    }
}
