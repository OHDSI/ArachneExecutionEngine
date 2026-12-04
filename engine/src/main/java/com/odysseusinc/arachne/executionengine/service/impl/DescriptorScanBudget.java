package com.odysseusinc.arachne.executionengine.service.impl;

import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared by every ZIP inspected during one job's runtime lookup. */
final class DescriptorScanBudget {
    private int entriesLeft;
    private long bytesLeft;

    DescriptorScanBudget(UploadArchiveLimits limits) {
        entriesLeft = limits.maxEntries();
        bytesLeft = limits.maxExpandedSize().toBytes();
    }

    InputStream entry(InputStream zip) {
        if (entriesLeft-- == 0) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Descriptor ZIP entry limit exceeded");
        }
        // Jackson can close its input; only the caller owns the archive and advances to the next entry.
        return new InputStream() {
            @Override
            public int read() throws IOException {
                int value = zip.read();
                charge(value < 0 ? 0 : 1);
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int allowed = (int) Math.min(length, Math.max(1L, bytesLeft));
                int count = zip.read(buffer, offset, allowed);
                charge(Math.max(0, count));
                return count;
            }
        };
    }

    private void charge(int bytes) {
        bytesLeft -= bytes;
        if (bytesLeft < 0) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Descriptor ZIP expanded size limit exceeded");
        }
    }
}
