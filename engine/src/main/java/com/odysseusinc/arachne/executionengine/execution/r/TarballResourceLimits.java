package com.odysseusinc.arachne.executionengine.execution.r;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("tarball.resources")
public record TarballResourceLimits(@DefaultValue("/sys/fs/cgroup/arachne-jobs") Path parent,
                                    @DefaultValue("1") BigDecimal cpus,
                                    @DefaultValue("8GB") DataSize memory,
                                    @DefaultValue("0B") DataSize swap,
                                    @DefaultValue("512") long pids) {
    public TarballResourceLimits {
        if (!parent.isAbsolute() || cpus.compareTo(new BigDecimal("0.01")) < 0
                || memory.toBytes() < DataSize.ofMegabytes(6).toBytes() || swap.isNegative() || pids < 1) {
            throw new IllegalArgumentException("Tarball R requires an absolute cgroup parent, at least 0.01 CPUs, "
                    + "6 MiB of memory, nonnegative additional swap and a positive PID limit");
        }
        // cpu.max uses microseconds, with a 100 ms period.
        cpus.movePointRight(5).longValueExact();
    }

    TarballCgroup createGroup() throws IOException {
        if (!Files.getFileStore(parent).type().equals("cgroup2")) {
            throw new IOException("Tarball R needs a delegated cgroup v2 directory at " + parent);
        }
        var group = new TarballCgroup(Files.createDirectory(parent.resolve("job-" + UUID.randomUUID())));
        try {
            group.configure("cpu.max", cpus.movePointRight(5).longValueExact() + " 100000");
            group.configure("memory.max", Long.toString(memory.toBytes()));
            group.configure("memory.swap.max", Long.toString(swap.toBytes()));
            group.configure("pids.max", Long.toString(pids));
            group.configure("memory.oom.group", "1");
            // Exercise the kill interface while the group is still empty.
            group.kill();
            return group;
        } catch (IOException | RuntimeException e) {
            Files.delete(group.path());
            throw e;
        }
    }
}
