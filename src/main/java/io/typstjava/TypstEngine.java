package io.typstjava;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Thread-safe reusable compiler. Close after the last request. */
public final class TypstEngine implements AutoCloseable {
    private final List<ResourceLoader> loaders;
    private final NativeHandle handle;
    private final CompileRequest.Builder project;
    private final EngineStatistics.Counters counters = new EngineStatistics.Counters();

    private TypstEngine(Builder builder, CompileRequest.Builder snapshot) {
        project = snapshot;
        loaders = Snapshots.copy(builder.loaders);
        try {
            long id = project.createEngine(builder.fonts.toArray(NativeBridge.EMPTY),
                    builder.aliases.toArray(NativeBridge.EMPTY), builder.cacheBytes,
                    builder.defaults.toArray(NativeBridge.EMPTY));
            handle = new NativeHandle(this, id);
        } catch (RuntimeException e) {
            throw NativeResult.translate(e);
        }
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private final List<byte[]> fonts = new ArrayList<>();
        private final List<byte[]> defaults = new ArrayList<>();
        private final List<byte[]> aliases = new ArrayList<>();
        private final List<ResourceLoader> loaders = new ArrayList<>();
        private int cacheBytes = 4 * 1024 * 1024;
        private Builder() {}

        /** Add a font or collection. The builder copies its bytes immediately. */
        public Builder addFont(byte[] data) { fonts.add(data.clone()); return this; }

        /** First available glyph wins. Typst's built-in fallback remains enabled. */
        public Builder defaultFont(String family, String... fallbacks) {
            defaults.clear();
            defaults.add(family.getBytes(UTF_8));
            for (String name : fallbacks) defaults.add(name.getBytes(UTF_8));
            return this;
        }

        public Builder discoverFonts() throws IOException {
            for (FontProvider provider : ServiceLoader.load(FontProvider.class)) {
                try (InputStream stream = provider.open()) {
                    fonts.add(Resources.read(stream, 128 * 1024 * 1024));
                }
                provider.aliases().forEach(this::fontAlias);
            }
            return this;
        }

        public Builder fontAlias(String alias, String family) {
            if (alias.trim().isEmpty()) throw new IllegalArgumentException("Empty font alias");
            aliases.add(alias.getBytes(UTF_8));
            aliases.add(family.getBytes(UTF_8));
            return this;
        }
        public Builder fontDirectory(Path directory) throws IOException {
            Resources.directory(directory,true,(path,data) -> fonts.add(data));
            return this;
        }
        public Builder systemFonts() throws IOException {
            for (Path root : Resources.systemFontRoots()) {
                if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) fontDirectory(root);
            }
            return this;
        }
        public Builder classpathFonts(String path) throws IOException {
            Resources.classpath(Thread.currentThread().getContextClassLoader(), path, true,
                    (name,data) -> fonts.add(data));
            return this;
        }
        public Builder templateRoot(Path root) {
            return loader(b -> Resources.directory(root,false,b::file));
        }
        public Builder classpathRoot(String path) {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            return loader(b -> Resources.classpath(cl,path,false,b::file));
        }
        public Builder loader(ResourceLoader loader) {
            loaders.add(Objects.requireNonNull(loader));
            return this;
        }
        public Builder packageDirectory(String spec, Path root) {
            return loader(b -> Resources.directory(root,false,(name,bytes) -> b.packageFile(spec,name,bytes)));
        }
        /** Limit parsed source reuse, in UTF-8 source bytes. Zero disables the engine cache. */
        public Builder sourceCacheBytes(int bytes) {
            if (bytes < 0) throw new IllegalArgumentException("Negative cache limit");
            cacheBytes = bytes;
            return this;
        }

        public TypstEngine build() {
            return new TypstEngine(this, snapshot(loaders));
        }
    }

    static CompileRequest.Builder snapshot(List<ResourceLoader> loaders) {
        CompileRequest.Builder project = CompileRequest.builder();
        try {
            for (ResourceLoader loader : loaders) loader.load(project);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load template resources", e);
        }
        return project.copy();
    }

    public TypstTemplate load(String entry) {
        return new TypstTemplate(this, entry, project, loaders);
    }

    RenderRequest request(String entry, CompileRequest.Builder snapshot) {
        handle.getId("Engine");
        return new RenderRequest(this, snapshot == project ? project.request(entry) : snapshot.copy().entry(entry));
    }

    List<Diagnostic> check(String entry, byte[] source) {
        try {
            return NativeResult.decode(NativeBridge.check(handle.getId("Engine"),
                    entry.getBytes(UTF_8), source)).warnings();
        } finally {
            synchronized (this) { }
        }
    }

    /** Unicode code points covered by at least one face of the specified family. */
    public BitSet coverage(String family) {
        try {
            return BitSet.valueOf(NativeBridge.coverage(handle.getId("Engine"), family.getBytes(UTF_8)));
        } finally {
            synchronized (this) { }
        }
    }

    /** Unique missing Unicode code points, ignoring control characters. */
    public int[] missingGlyphs(String text, String... families) {
        BitSet available = new BitSet();
        if (families.length == 0) available = coverage("");
        for (String family : families) available.or(coverage(family));
        BitSet covered = available;
        return text.codePoints().filter(c -> !Character.isISOControl(c) && !covered.get(c)).distinct().toArray();
    }

    /** Start a request from the configured resource snapshot. */
    public RenderRequest render(String entry) {
        return request(entry, project);
    }

    public FontCatalog fonts() {
        try {
            return new FontCatalog(NativeBridge.fonts(handle.getId("Engine")));
        } finally {
            synchronized (this) { }
        }
    }
    public EngineStatistics statistics() {
        try {
            return new EngineStatistics(counters, NativeBridge.cache(handle.getId("Engine"), false));
        } finally {
            synchronized (this) { }
        }
    }
    /** Clear engine syntax trees and evict process-wide Typst memoization entries. */
    public void clearCaches() {
        try {
            NativeBridge.cache(handle.getId("Engine"), true);
        } finally {
            synchronized (this) { }
        }
    }

    /** Compile an isolated request. Use render to load an engine template snapshot. */
    public TypstDocument compile(CompileRequest request) {
        Objects.requireNonNull(request);
        long id = handle.getId("Engine");
        long start = System.nanoTime();
        try {
            return new TypstDocument(NativeResult.decode(request.compile(id)), counters);
        } catch (RuntimeException e) {
            counters.failed.increment();
            throw NativeResult.translate(e);
        } finally {
            counters.duration.add(System.nanoTime()-start);
            counters.compiled.increment();
            synchronized (this) { } // Java 8 reachability fence.
        }
    }

    public PdfResult compilePdf(CompileRequest request) { return compilePdf(request, PdfOptions.DEFAULT); }
    public PdfResult compilePdf(CompileRequest request, PdfOptions options) {
        try (TypstDocument doc = compile(request)) { return doc.pdf(options); }
    }
    public PageResult compilePng(CompileRequest request) { return compilePng(request, PngOptions.DEFAULT); }
    public PageResult compilePng(CompileRequest request, PngOptions options) {
        try (TypstDocument doc = compile(request)) { return doc.toPng(options); }
    }
    public PageResult compileSvg(CompileRequest request) {
        try (TypstDocument doc = compile(request)) { return doc.toSvg(); }
    }
    @Override public void close() { handle.release(); }
}
