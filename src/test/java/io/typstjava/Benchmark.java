package io.typstjava;

import java.util.Arrays;
import java.util.Locale;
import static java.nio.charset.StandardCharsets.UTF_8;

/** End-to-end latency for a reused engine and a different data file per request. */
public final class Benchmark {
    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        if (count <= 0) throw new IllegalArgumentException("iterations must be positive");
        long[] elapsed = new long[count];
        long total = 0;
        try (TypstEngine engine = TypstEngine.builder().build()) {
            for (int i = -10; i < count; i++) {
                long start = System.nanoTime();
                CompileRequest request = CompileRequest.builder()
                        .source("main.typ", "= Invoice\nOrder number: #read(\"number.txt\")\n")
                        .file("number.txt", Integer.toString(i).getBytes(UTF_8)).build();
                PdfResult pdf = engine.compilePdf(request);
                if (i >= 0) {
                    elapsed[i] = System.nanoTime() - start;
                    total += pdf.bytes().length;
                }
            }
        }
        Arrays.sort(elapsed);
        System.out.printf(Locale.ROOT, "%d PDFs, %d bytes, mean %.3f ms, p50 %.3f ms, p95 %.3f ms%n",
                count, total, Arrays.stream(elapsed).average().getAsDouble() / 1e6,
                elapsed[(count - 1) / 2] / 1e6, elapsed[(int) Math.ceil(count * .95) - 1] / 1e6);
    }
}
