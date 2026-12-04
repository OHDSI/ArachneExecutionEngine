package com.odysseusinc.arachne.executionengine.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("submission.archive")
public record UploadArchiveLimits(DataSize maxExpandedSize, Integer maxEntries) {
    public static final UploadArchiveLimits DEFAULTS = new UploadArchiveLimits(null, null);

    public UploadArchiveLimits {
        maxExpandedSize = maxExpandedSize == null ? DataSize.ofGigabytes(1) : maxExpandedSize;
        maxEntries = maxEntries == null ? 10_000 : maxEntries;
        if (maxExpandedSize.toBytes() <= 0 || maxEntries <= 0) {
            throw new IllegalArgumentException("Submission archive limits must be positive");
        }
    }
}
