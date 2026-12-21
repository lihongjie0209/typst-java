package io.typstjava;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RendererIT {
    @Test void orderedBatchIsolatedInputsAndClose() throws Exception {
        try (TypstEngine engine = TypstEngine.builder()
                .loader(b -> b.source("order.typ","#assert(sys.inputs == std.sys.inputs)\n#sys.inputs.data")).build()) {
            TypstRenderer renderer = TypstRenderer.builder().engine(engine).parallelism(4).queueCapacity(6).build();
            try (TypstRenderer ignored = renderer) {
                List<Integer> orders = new ArrayList<>();
                for (int i = 0; i < 60; i++) orders.add(i);
                List<byte[]> result = renderer.renderBatch("order.typ", orders);
                assertEquals(60, result.size());
                for (int i = 0; i < result.size(); i++) assertEquals(String.valueOf(i), CompilerIT.text(result.get(i)));
                assertEquals(0, renderer.rejectedCount());
                assertEquals(0, renderer.queueSize());
                assertTrue(renderer.activeCount() <= 4);
                assertThrows(CompletionException.class, () -> renderer.renderAsync(CompileRequest.of("#unknown")).join());
                assertThrows(IllegalArgumentException.class, () -> renderer.renderAsync("missing", "data"));
            }
            assertThrows(RejectedExecutionException.class, () -> renderer.renderAsync(CompileRequest.of("X")));
            assertEquals(1, renderer.rejectedCount());
            assertEquals(61,engine.statistics().getCompileCount());
        }
    }

    @Test void queueSaturationAndDrain() throws Exception {
        TypstRenderer renderer = TypstRenderer.builder().parallelism(1).queueCapacity(1).build();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<byte[]> last;
        try {
            CompletableFuture<byte[]> job = renderer.submit(() -> {
                assertThrows(IllegalStateException.class, () -> renderer.renderBatch("x", Collections.emptyList()));
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("Timed out");
                } catch (InterruptedException e) { throw new AssertionError(e); }
                return new byte[0];
            });
            assertTrue(entered.await(30, TimeUnit.SECONDS));
            last = renderer.renderAsync(CompileRequest.of("Last"));
            assertFalse(job.isDone());
            assertEquals(1,renderer.queueSize());
            assertThrows(RejectedExecutionException.class, () -> renderer.renderAsync(CompileRequest.of("Full")));
        } finally {
            release.countDown();
            renderer.close();
        }
        assertEquals("Last",CompilerIT.text(last.join()));
        renderer.close();
    }

    @Test void workerCanRequestShutdown() throws Exception {
        try (TypstRenderer renderer = TypstRenderer.builder().parallelism(1).build()) {
            renderer.submit(() -> {
                renderer.close();
                return new byte[0];
            }).get(30, TimeUnit.SECONDS);
            assertThrows(RejectedExecutionException.class, () -> renderer.renderAsync(CompileRequest.of("Late")));
        }
    }

    @Test void ownedRendererAndInvalidSizes(@TempDir Path dir) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> TypstRenderer.builder().parallelism(0).build());
        assertThrows(IllegalArgumentException.class, () -> TypstRenderer.builder().queueCapacity(-1).build());
        Path path = dir.resolve("template.typ");
        Files.write(path,"#sys.inputs.data".getBytes(UTF_8));
        try (TypstRenderer renderer = TypstRenderer.builder().build()) {
            assertEquals("Invoice",CompilerIT.text(renderer.renderAsync(path.toString(),"Invoice").join()));
            assertThrows(java.io.UncheckedIOException.class, () -> renderer.renderAsync("classpath:no-file", 1));
        }
    }
}
