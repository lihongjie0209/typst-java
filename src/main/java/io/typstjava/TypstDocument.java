package io.typstjava;

import java.nio.ByteBuffer;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A reusable layout. Its lifetime is independent of the engine that created it. */
public final class TypstDocument implements AutoCloseable {
    private final NativeHandle handle;
    private final List<Diagnostic> warnings;
    private final EngineStatistics.Counters counters;
    private final Page[] pages;

    TypstDocument(PageResult layout, EngineStatistics.Counters counters) {
        ByteBuffer data = ByteBuffer.wrap(layout.pages().get(0));
        handle = new NativeHandle(this, data.getLong());
        warnings = layout.warnings();
        this.counters = counters;
        pages = new Page[data.remaining()/16];
        for (int i=0; i<pages.length; i++) pages[i] = new Page(i, data.getDouble(), data.getDouble());
    }

    public List<Diagnostic> warnings() { return warnings; }
    public int pageCount() { return pages.length; }

    /** Select a page by zero-based index. */
    public Page page(int index) { return pages[index]; }

    public byte[] toPdf() { return toPdf(PdfOptions.DEFAULT); }
    public byte[] toPdf(PdfOptions options) { return pdf(options).bytes(); }

    PdfResult pdf(PdfOptions options) {
        PageResult out = export(0, options.first, options.last, 0, options.options);
        return new PdfResult(out.pages().get(0), out.warnings());
    }
    public PageResult toPng() { return toPng(PngOptions.DEFAULT); }
    public PageResult toPng(PngOptions options) {
        return export(1, 0, 0, options.dpi(), NativeBridge.EMPTY);
    }
    public PageResult toSvg() { return export(2, 0, 0, 0, NativeBridge.EMPTY); }

    private PageResult export(int format, int first, int last, int dpi, byte[][] options) {
        long id = handle.getId("Document");
        try {
            PageResult result = NativeResult.decode(NativeBridge.export(id, format, first, last, dpi, options));
            return new PageResult(result.pages(), warnings);
        } catch (TypstCompileException error) {
            counters.exportFailures.increment();
            List<Diagnostic> all = new ArrayList<>(warnings);
            all.addAll(error.diagnostics());
            throw new TypstCompileException(error.diagnostics().get(0), all);
        } catch (RuntimeException error) {
            counters.exportFailures.increment();
            throw NativeResult.translate(error);
        } finally {
            counters.exports.increment();
            synchronized (this) { } // Keep the owner reachable through JNI on Java 8.
        }
    }

    /** JSON array of matching elements. Supports heading, metadata, figure and angle-bracket labels. */
    public String query(String selector) {
        if (selector.trim().isEmpty()) throw new IllegalArgumentException("Missing selector");
        return new String(inspect(selector)[0], UTF_8);
    }

    /** Files read by this layout, including the entry and any imported packages. */
    public List<String> dependencies() {
        try {
            List<String> files = new ArrayList<>();
            for (byte[] name : NativeBridge.dependencies(handle.getId("Document")))
                files.add(new String(name, UTF_8));
            return Collections.unmodifiableList(files);
        } finally {
            synchronized (this) { }
        }
    }

    public List<Heading> headings() {
        List<Heading> result = new ArrayList<>();
        for (byte[] row : inspect("")) result.add(new Heading(row));
        return Collections.unmodifiableList(result);
    }

    private byte[][] inspect(String selector) {
        try {
            return NativeBridge.query(handle.getId("Document"), selector.getBytes(UTF_8));
        } catch (RuntimeException e) {
            throw NativeResult.translate(e);
        } finally {
            synchronized (this) { }
        }
    }

    @Override public void close() { handle.release(); }

    /** Page dimensions are in typographic points. Export requires an open document. */
    public final class Page {
        private final int index;
        private final double width, height;
        private Page(int index, double width, double height) {
            this.index = index;
            this.width = width;
            this.height = height;
        }
        public double width() { return width; }
        public double height() { return height; }
        public byte[] toPng(int dpi) {
            return export(1, index+1, index+1, dpi, NativeBridge.EMPTY).pages().get(0);
        }
        public String toSvg() {
            return new String(export(2, index+1, index+1, 0, NativeBridge.EMPTY).pages().get(0), UTF_8);
        }
    }
}
