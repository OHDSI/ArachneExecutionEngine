package com.odysseusinc.arachne.executionengine.config.properties;

import com.github.dockerjava.api.model.HostConfig;
import java.math.BigDecimal;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("docker.resources")
public record DockerResourceLimits(@DefaultValue("1") BigDecimal cpus,
                                   @DefaultValue("8GB") DataSize memory,
                                   @DefaultValue("0B") DataSize swap,
                                   @DefaultValue("512") long pids) {
    public DockerResourceLimits {
        if (cpus.compareTo(new BigDecimal("0.01")) < 0 || memory.toBytes() < DataSize.ofMegabytes(6).toBytes()
                || swap.toBytes() < 0 || pids < 1) {
            throw new IllegalArgumentException("Docker R requires at least 0.01 CPUs, 6 MiB of memory, "
                    + "nonnegative additional swap and a positive PID limit");
        }
        try {
            cpus.movePointRight(9).longValueExact();
            Math.addExact(memory.toBytes(), swap.toBytes());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Docker R CPU or combined memory and swap limit is not representable", e);
        }
    }

    public void applyTo(HostConfig config) {
        config.withNanoCPUs(cpus.movePointRight(9).longValueExact())
                .withMemory(memory.toBytes())
                // Docker's MemorySwap includes RAM. Equal limits disable swap.
                .withMemorySwap(memory.toBytes() + swap.toBytes())
                .withPidsLimit(pids);
    }

    public void verify(HostConfig effective) {
        if (effective == null || !Objects.equals(effective.getNanoCPUs(), cpus.movePointRight(9).longValueExact())
                || !Objects.equals(effective.getMemory(), memory.toBytes())
                || !Objects.equals(effective.getMemorySwap(), memory.toBytes() + swap.toBytes())
                || !Objects.equals(effective.getPidsLimit(), pids)) {
            throw new IllegalStateException("Docker daemon did not retain the configured Docker R resource limits");
        }
    }
}
