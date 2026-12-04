package com.odysseusinc.arachne.executionengine.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("submission.results")
public record ResultLimits(@DefaultValue("1GB") DataSize maxSize,
                           @DefaultValue("4") int maxConcurrentSnapshots,
                           @DefaultValue("65536") int maxStdoutChars,
                           @DefaultValue("10000") int maxZipEntries,
                           @DefaultValue("4MB") DataSize maxZipMetadataSize) {
    public ResultLimits {
        if (maxSize.toBytes() <= 0 || maxConcurrentSnapshots <= 0 || maxStdoutChars <= 0
                || maxZipEntries <= 0 || maxZipMetadataSize.toBytes() <= 0) {
            throw new IllegalArgumentException("Submission result limits must be positive");
        }
    }
}
