package io.typstjava;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Bounded PDF renderer. Submissions fail immediately when the queue is full. */
public final class TypstRenderer implements AutoCloseable {
    private final TypstEngine engine;
    private final int capacity;
    private final boolean owned;
    private final ThreadPoolExecutor workers;
    private final LongAdder rejected = new LongAdder();
    private final ThreadLocal<Boolean> worker = new ThreadLocal<>();

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private int parallelism = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        private int capacity = 64;
        private TypstEngine engine;
        private Builder() {}
        public Builder parallelism(int value) { parallelism = value; return this; }
        public Builder queueCapacity(int value) { capacity = value; return this; }
        /** The supplied engine remains owned by the caller. */
        public Builder engine(TypstEngine value) { engine = Objects.requireNonNull(value); return this; }
        public TypstRenderer build() {
            if (parallelism <= 0 || capacity <= 0) throw new IllegalArgumentException("Expected positive sizes");
            return new TypstRenderer(this);
        }
    }

    private TypstRenderer(Builder builder) {
        capacity = builder.capacity;
        owned = builder.engine == null;
        engine = owned ? TypstEngine.builder().build() : builder.engine;
        AtomicInteger thread = new AtomicInteger();
        workers = new ThreadPoolExecutor(builder.parallelism, builder.parallelism, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity), task -> new Thread(null, () -> {
                    worker.set(true);
                    task.run();
                }, "typst-render-" + thread.incrementAndGet(), 4L << 20)) {
            @Override protected void terminated() {
                if (owned) engine.close();
            }
        };
    }

    public int activeCount() { return workers.getActiveCount(); }
    public int queueSize() { return workers.getQueue().size(); }
    public long rejectedCount() { return rejected.sum(); }

    /** Bind data under sys.inputs.data. Without an engine, entry is a standalone path or classpath resource. */
    public CompletableFuture<byte[]> renderAsync(String entry, Object data) {
        return renderAsync(request(entry, data));
    }

    private CompileRequest request(String entry, Object data) {
        if (owned) {
            try {
                return Typst.render(entry).data("data", data).snapshot();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return engine.render(entry).data("data", data).snapshot();
    }

    public CompletableFuture<byte[]> renderAsync(CompileRequest request) {
        Objects.requireNonNull(request);
        return submit(() -> engine.compilePdf(request).bytes());
    }

    CompletableFuture<byte[]> submit(java.util.function.Supplier<byte[]> operation) {
        try {
            return CompletableFuture.supplyAsync(operation, workers);
        } catch (RejectedExecutionException full) {
            rejected.increment();
            throw full;
        }
    }

    /** Drain a bounded window in input order. Run from a producer thread, not a completion callback. */
    public void renderBatch(String entry, Iterable<?> rows, Consumer<byte[]> sink) {
        if (worker.get() != null) throw new IllegalStateException("Batch cannot wait on its own worker");
        Deque<CompletableFuture<byte[]>> pending = new ArrayDeque<>();
        try {
            for (Object row : rows) {
                if (pending.size() == capacity) sink.accept(pending.remove().join());
                pending.add(renderAsync(entry, row));
            }
            while (!pending.isEmpty()) sink.accept(pending.remove().join());
        } finally {
            for (CompletableFuture<byte[]> job : pending) job.cancel(false);
        }
    }

    public List<byte[]> renderBatch(String entry, Iterable<?> rows) {
        List<byte[]> result = new ArrayList<>();
        renderBatch(entry, rows, result::add);
        return result;
    }

    /** Drain accepted work. From a worker callback shutdown completes after that callback returns. */
    @Override public void close() {
        workers.shutdown();
        if (worker.get() != null) return;
        boolean interrupted = false;
        try {
            while (!workers.isTerminated()) {
                try {
                    workers.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
