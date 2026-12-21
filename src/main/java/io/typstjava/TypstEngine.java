package io.typstjava;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Thread-safe reusable compiler. Close after the last request. */
public final class TypstEngine implements AutoCloseable {
    private final EngineHandle handle;

    private TypstEngine(byte[][] fonts) {
        try {
            handle = new EngineHandle(this, fonts);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new TypstNativeException("Engine initialization failed", e);
        }
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private final List<byte[]> fonts = new ArrayList<>();
        private Builder() {}
        /** Add a font or collection. The builder copies its bytes immediately. */
        public Builder addFont(byte[] data) {
            fonts.add(data.clone());
            return this;
        }
        public TypstEngine build() { return new TypstEngine(fonts.toArray(new byte[0][])); }
    }

    private PageResult compile(CompileRequest request, int format) {
        Objects.requireNonNull(request);
        long id = handle.getId();
        byte[][] rows;
        try {
            rows = request.compile(id, format);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new TypstNativeException("Native compilation failed", e);
        } finally {
            // Java 8 reachability fence. Never hold this monitor during native compilation.
            synchronized (this) { }
        }
        return NativeResult.decode(rows);
    }

    public PdfResult compilePdf(CompileRequest request) {
        PageResult result = compile(request, 0);
        return new PdfResult(result.pages().get(0), result.warnings());
    }

    /** Render at 144 dpi. */
    public PageResult compilePng(CompileRequest request) { return compile(request, 1); }

    public PageResult compileSvg(CompileRequest request) { return compile(request, 2); }

    /** Idempotent. Compilations already holding a native engine reference can finish. */
    @Override public void close() { handle.release(); }
}
