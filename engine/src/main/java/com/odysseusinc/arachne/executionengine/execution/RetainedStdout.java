package com.odysseusinc.arachne.executionengine.execution;

/** A bounded prefix of process output, shared by progress, status and result delivery. */
public final class RetainedStdout {
    private static final String MARKER = "\n[stdout truncated]\n";
    private final StringBuilder text = new StringBuilder();
    private final int limit;
    private boolean truncated;
    private int reported;

    public RetainedStdout(int limit) {
        this.limit = limit;
    }

    public static String limit(String value, int limit) {
        return value == null || value.length() <= limit ? value : new RetainedStdout(limit).append(value).toString();
    }

    public synchronized RetainedStdout append(CharSequence value) {
        if (truncated) {
            return this;
        }
        if (value == null) {
            value = "null";
        }
        int remaining = limit - text.length();
        if (value.length() <= remaining) {
            text.append(value);
        } else {
            int markerLength = Math.min(MARKER.length(), limit);
            int prefix = limit - markerLength;
            if (text.length() > prefix) {
                text.setLength(prefix);
            } else {
                text.append(value, 0, prefix - text.length());
            }
            if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
                text.setLength(text.length() - 1);
            }
            reported = Math.min(reported, text.length());
            text.append(MARKER, 0, markerLength);
            truncated = true;
        }
        return this;
    }

    public synchronized String drainDelta() {
        String delta = text.substring(reported);
        reported = text.length();
        return delta;
    }

    @Override
    public synchronized String toString() {
        return text.toString();
    }
}
