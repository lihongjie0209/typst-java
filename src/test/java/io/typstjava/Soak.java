package io.typstjava;

import java.util.concurrent.TimeUnit;

/** Long-running changing-data smoke test. Track process RSS separately. */
public final class Soak {
    public static void main(String[] args) {
        long count = Long.parseLong(args[0]);
        long duration = TimeUnit.SECONDS.toNanos(Long.parseLong(args[1]));
        long start = System.nanoTime();
        try (TypstEngine engine = TypstEngine.builder()
                .loader(b -> b.source("order.typ", "= Order\n#sys.inputs.data")).build()) {
            TypstTemplate template = engine.load("order.typ");
            long i = 0;
            while (i < count || System.nanoTime() - start < duration) {
                byte[] pdf = template.render(i++).pdf();
                if (pdf.length < 4 || pdf[0] != '%') throw new AssertionError("Invalid output");
                if (i % 1000 == 0) {
                    EngineStatistics stats = engine.statistics();
                    if (stats.getCacheSize() != 1 || stats.getExportCount() != i) throw new AssertionError();
                    System.out.printf("%d PDFs, %d cached source bytes, %d hits%n",
                            i, stats.getCachedSourceBytes(), stats.getCacheHits());
                }
            }
        }
    }
}
