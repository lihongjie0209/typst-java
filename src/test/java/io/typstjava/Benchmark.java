package io.typstjava;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntToLongFunction;

/** Single-thread latency with a reused template and changing order number. */
public final class Benchmark {
    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        if (count <= 0) throw new IllegalArgumentException("iterations must be positive");
        try (TypstEngine engine = TypstEngine.builder()
                .loader(b -> b.source("main.typ", "= Invoice\nOrder number: #sys.inputs.number")).build()) {
            measure("PDF", count, i -> engine.render("main.typ").data("number", i).pdf().length);
            measure("PDF + SVG", count, i -> {
                try (TypstDocument doc = engine.render("main.typ").data("number", i).compile()) {
                    return doc.toPdf().length + doc.toSvg().pages().get(0).length;
                }
            });
            EngineStatistics stats = engine.statistics();
            System.out.printf(Locale.ROOT, "Including warmup: %d layouts, %d exports, %d hits, %d misses%n",
                    stats.getCompileCount(), stats.getExportCount(), stats.getCacheHits(), stats.getCacheMisses());
        }
    }

    private static void measure(String mode, int count, IntToLongFunction render) {
        long[] elapsed = new long[count];
        long total = 0;
        for (int i = -10; i < count; i++) {
            long start = System.nanoTime();
            long bytes = render.applyAsLong(i);
            if (i >= 0) {
                elapsed[i] = System.nanoTime() - start;
                total += bytes;
            }
        }
        Arrays.sort(elapsed);
        System.out.printf(Locale.ROOT, "%s, %d orders, %d bytes, mean %.3f ms, p50 %.3f ms, p95 %.3f ms%n",
                mode, count, total, Arrays.stream(elapsed).average().getAsDouble() / 1e6,
                elapsed[(count - 1) / 2] / 1e6, elapsed[(int) Math.ceil(count * .95) - 1] / 1e6);
    }
}
