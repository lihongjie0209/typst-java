package io.typstjava;

import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.binder.MeterBinder;

/** Bind one engine per name. Remove the meters before closing the engine. */
public final class TypstMetrics implements MeterBinder {
    private final TypstEngine engine;
    private final String name;
    public TypstMetrics(TypstEngine engine, String name) {
        this.engine = engine;
        this.name = name;
    }
    @Override public void bindTo(MeterRegistry registry) {
        FunctionCounter.builder("typst.compile", engine, e -> e.statistics().getCompileCount())
                .tag("engine", name).register(registry);
        FunctionCounter.builder("typst.compile.failures", engine, e -> e.statistics().getFailureCount())
                .tag("engine", name).register(registry);
        FunctionCounter.builder("typst.cache.hits", engine, e -> e.statistics().getCacheHits())
                .tag("engine", name).register(registry);
        FunctionCounter.builder("typst.cache.misses", engine, e -> e.statistics().getCacheMisses())
                .tag("engine", name).register(registry);
        FunctionCounter.builder("typst.exports", engine, e -> e.statistics().getExportCount())
                .tag("engine", name).register(registry);
        FunctionCounter.builder("typst.export.failures", engine, e -> e.statistics().getExportFailureCount())
                .tag("engine", name).register(registry);
        Gauge.builder("typst.source.bytes", engine, e -> e.statistics().getCachedSourceBytes())
                .tag("engine", name).register(registry);
        Gauge.builder("typst.compile.mean.seconds", engine, e -> e.statistics().getAverageDuration().toNanos()/1e9)
                .tag("engine", name).register(registry);
    }
}
