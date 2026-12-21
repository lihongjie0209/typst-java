package io.typstjava;

import java.util.*;

/** A checked entry bound to a reusable engine. Reload replaces the snapshot for future calls. */
public final class TypstTemplate {
    private final TypstEngine engine;
    private final String entry;
    private final List<ResourceLoader> loaders;
    private final Map<String, Class<?>> schema = new LinkedHashMap<>();
    private volatile CompileRequest.Builder current;

    TypstTemplate(TypstEngine engine, String entry, CompileRequest.Builder project, List<ResourceLoader> loaders) {
        this.engine = engine;
        this.entry = CompileRequest.validate(entry);
        this.loaders = loaders;
        check(project);
        current = project;
    }

    private List<Diagnostic> check(CompileRequest.Builder project) {
        byte[] source = project.sourceBytes(entry);
        if (source == null) throw new IllegalArgumentException("Missing entry " + entry);
        return engine.check(entry, source);
    }

    public List<Diagnostic> check() { return check(current); }

    /** Loaders run again. Failed entry validation leaves the previous snapshot available. */
    public synchronized void reload() {
        CompileRequest.Builder next = TypstEngine.snapshot(loaders);
        check(next);
        current = next;
    }

    public synchronized TypstTemplate require(String key, Class<?> type) {
        if (key.isEmpty()) throw new IllegalArgumentException("Empty key");
        schema.put(key, Objects.requireNonNull(type));
        return this;
    }

    public synchronized RenderRequest render() {
        return engine.request(entry, current).require(new LinkedHashMap<>(schema));
    }
    /** Bind a single object under sys.inputs.data. */
    public RenderRequest render(Object data) { return render().data("data", data); }
}
