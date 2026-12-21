package io.typstjava;

import java.util.ArrayList;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LifecycleIT {
    @Test void sameNamesRemainIsolated() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try (TypstEngine engine = TypstEngine.builder().build()) {
            ArrayList<Future<String>> results = new ArrayList<Future<String>>();
            for (int i = 0; i < 48; i++) {
                String value = "Order" + i;
                results.add(pool.submit(() -> {
                    CompileRequest request = CompileRequest.builder().source("main.typ", "#read(\"value.txt\")")
                            .file("value.txt", value.getBytes(UTF_8)).build();
                    return CompilerIT.text(engine.compilePdf(request).bytes());
                }));
            }
            for (int i = 0; i < results.size(); i++)
                assertEquals("Order" + i, results.get(i).get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void concurrentClose() throws Exception {
        CompileRequest request = CompileRequest.of("Good");
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            for (int round = 0; round < 10; round++) {
                TypstEngine engine = TypstEngine.builder().build();
                CyclicBarrier start = new CyclicBarrier(5);
                ArrayList<Future<?>> calls = new ArrayList<Future<?>>();
                for (int i = 0; i < 4; i++) {
                    calls.add(pool.submit(() -> {
                        start.await();
                        try {
                            assertEquals("Good", CompilerIT.text(engine.compilePdf(request).bytes()));
                        } catch (IllegalStateException closed) {
                            assertEquals("Engine closed", closed.getMessage());
                        }
                        return null;
                    }));
                }
                start.await();
                engine.close();
                engine.close();
                for (Future<?> call : calls) call.get(60, TimeUnit.SECONDS);
                assertThrows(IllegalStateException.class, () -> engine.compilePdf(request));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void manyLocalReferences() throws Exception {
        CompileRequest.Builder builder = CompileRequest.builder().source("main.typ", "#include \"p999.typ\"");
        for (int i = 0; i < 1000; i++) builder.source("p" + i + ".typ", "File" + i);
        try (TypstEngine engine = TypstEngine.builder().build()) {
            assertEquals("File999", CompilerIT.text(engine.compilePdf(builder.build()).bytes()));
        }
    }

    @Test void nativeBoundaryChecks() {
        byte[][] empty = {};
        byte[] name = "main.typ".getBytes(UTF_8);
        long id = NativeBridge.create(empty, empty, 0, empty, empty, empty, empty);
        try {
            assertThrows(IllegalArgumentException.class, () ->
                    NativeBridge.create(empty, empty, -1, empty, empty, empty, empty));
            assertThrows(IllegalArgumentException.class, () ->
                    NativeBridge.layout(id, name, empty, new byte[][]{name}, empty, new byte[0], false));
            assertThrows(IllegalArgumentException.class, () ->
                    NativeBridge.layout(id, new byte[]{-1}, empty, empty, empty, new byte[0], false));
            assertThrows(IllegalArgumentException.class, () ->
                    NativeBridge.layout(id, name, empty, empty, empty, new byte[0], false));
        } finally {
            NativeBridge.destroy(id);
        }
        assertThrows(IllegalStateException.class, () ->
                NativeBridge.layout(id, name, empty, empty, empty, new byte[0], false));
    }
}
