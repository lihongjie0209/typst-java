package io.typstjava;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.atomic.LongAdder;

/** Per-engine cumulative counters. Cache bytes measure UTF-8 source text, not process RSS. */
public final class EngineStatistics {
    static final class Counters {
        final LongAdder compiled = new LongAdder();
        final LongAdder failed = new LongAdder();
        final LongAdder duration = new LongAdder();
        final LongAdder exports = new LongAdder();
        final LongAdder exportFailures = new LongAdder();
    }
    private final long compiled, failed, duration, exports, exportFailures;
    private final long hits, misses, evictions, entries, bytes, fontBytes, projectBytes;

    EngineStatistics(Counters counters, byte[] data) {
        compiled = counters.compiled.sum();
        failed = counters.failed.sum();
        duration = counters.duration.sum();
        exports = counters.exports.sum();
        exportFailures = counters.exportFailures.sum();
        ByteBuffer cache = ByteBuffer.wrap(data);
        hits = cache.getLong();
        misses = cache.getLong();
        evictions = cache.getLong();
        entries = cache.getLong();
        bytes = cache.getLong();
        fontBytes = cache.getLong();
        projectBytes = cache.getLong();
    }

    /** Completed layout attempts, including failures. */
    public long getCompileCount() { return compiled; }
    public long getFailureCount() { return failed; }
    public Duration getAverageDuration() { return Duration.ofNanos(compiled == 0 ? 0 : duration/compiled); }
    public long getExportCount() { return exports; }
    public long getExportFailureCount() { return exportFailures; }
    public long getFontBytes() { return fontBytes; }
    public long getProjectBytes() { return projectBytes; }
    public long getCacheHits() { return hits; }
    public long getCacheMisses() { return misses; }
    public long getCacheEvictions() { return evictions; }
    public long getCacheSize() { return entries; }
    public long getCachedSourceBytes() { return bytes; }
}
