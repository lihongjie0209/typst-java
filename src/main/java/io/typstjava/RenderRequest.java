package io.typstjava;

import java.io.*;
import java.util.*;

/** Fluent template invocation. Create a separate request for each calling thread. */
public final class RenderRequest {
    private Map<String, Class<?>> schema = Collections.emptyMap();
    private final TypstEngine engine;
    private final CompileRequest.Builder builder;
    RenderRequest(TypstEngine engine, CompileRequest.Builder builder) {
        this.engine = engine;
        this.builder = builder;
    }
    public RenderRequest data(String key, Object value) { builder.data(key, value); return this; }
    public RenderRequest file(String path, byte[] data) { builder.file(path, data); return this; }
    public RenderRequest stream(String path, InputStream input) throws IOException {
        return file(path, Resources.read(input, Integer.MAX_VALUE));
    }
    RenderRequest require(Map<String, Class<?>> types) { schema = types; return this; }
    CompileRequest snapshot() {
        builder.validateInputs(schema);
        return builder.build();
    }
    /** Write the PDF without closing the caller's stream. */
    public void writePdf(OutputStream output) throws IOException { output.write(pdf()); }
    public TypstDocument compile() { return engine.compile(snapshot()); }
    public byte[] pdf() { return pdf(PdfOptions.DEFAULT); }
    public byte[] pdf(PdfOptions options) { return engine.compilePdf(snapshot(), options).bytes(); }
}
