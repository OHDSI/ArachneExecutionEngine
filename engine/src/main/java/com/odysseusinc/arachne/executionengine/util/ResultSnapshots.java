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
    private final long maxBytes;

    public ResultSnapshots(ResultLimits limits) {
        slots = new Semaphore(limits.maxConcurrentSnapshots());
        maxBytes = limits.maxSize().toBytes();
    }

    public ResultFiles collect(Path job, String exclusions, long stdoutBytes) throws IOException {
        if (stdoutBytes > maxBytes) {
            throw sizeExceeded();
        }
        if (!slots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "All result snapshot slots are in use");
        }
        try {
            return ResultFiles.collect(job, exclusions, maxBytes - stdoutBytes, slots::release);
        } catch (IOException | RuntimeException | Error failure) {
            slots.release();
            throw failure;
        }
    }

    static ResponseStatusException sizeExceeded() {
        return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Total analysis result size limit exceeded");
    }
}
