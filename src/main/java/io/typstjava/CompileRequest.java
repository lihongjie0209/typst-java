package io.typstjava;

import java.util.LinkedHashMap;
import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable, reusable snapshot of a virtual Typst project. */
public final class CompileRequest {
    private static final class Key extends java.util.AbstractMap.SimpleImmutableEntry<String, String> {
        Key(String root, String path) { super(root, path); }
        String root() { return getKey(); }
        String path() { return getValue(); }
    }
    private final byte[] entry, inputs;
    private final byte[][] packages, paths, contents;

    private final boolean project;

    private CompileRequest(Builder b, boolean snapshot) {
        project = b.base != null;
        if (!snapshot && b.sourceBytes(b.entry) == null)
            throw new IllegalArgumentException("Missing entry " + b.entry);
        inputs = InputEncoder.encode(b.inputs);
        entry = b.entry.getBytes(UTF_8);
        packages = new byte[b.files.size()][];
        paths = new byte[b.files.size()][];
        contents = new byte[b.files.size()][];
        int i = 0;
        for (Map.Entry<Key, byte[]> pair : b.files.entrySet()) {
            Key key = pair.getKey();
            packages[i] = key.root().getBytes(UTF_8);
            paths[i] = key.path().getBytes(UTF_8);
            contents[i++] = pair.getValue();
        }
    }

    byte[][] compile(long handle) {
        return NativeBridge.layout(handle, entry, packages, paths, contents, inputs, project);
    }

    public static Builder builder() { return new Builder(); }

    public static CompileRequest of(String source) {
        return builder().source("main.typ", source).build();
    }

    static String validate(String path) {
        if (path.contains("\\") || path.contains(":") || path.indexOf(0) >= 0)
            throw new IllegalArgumentException("Invalid virtual path " + path);
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals(".."))
                throw new IllegalArgumentException("Invalid virtual path " + path);
        }
        return path;
    }

    public static final class Builder {
        private final Map<Key, byte[]> files = new LinkedHashMap<>();
        private final Map<String,Object> inputs = new LinkedHashMap<>();
        private Builder base;
        private String entry = "main.typ";
        private Builder() {}

        /** Bind data to sys.inputs. Objects are snapshotted at build time. */
        public Builder data(String key, Object value) {
            if (key.isEmpty() || inputs.containsKey(key)) throw new IllegalArgumentException("Invalid or duplicate input " + key);
            inputs.put(key, value);
            return this;
        }

        byte[] sourceBytes(String path) {
            Key key = new Key("", path);
            return files.containsKey(key) ? files.get(key) : base == null ? null : base.files.get(key);
        }

        Builder request(String name) {
            Builder b = builder().entry(name);
            b.base = this;
            b.inputs.putAll(inputs);
            return b;
        }

        long createEngine(byte[][] fonts, byte[][] aliases, int limit, byte[][] defaults) {
            CompileRequest snapshot = new CompileRequest(this, true);
            return NativeBridge.create(fonts, aliases, limit, defaults,
                    snapshot.packages, snapshot.paths, snapshot.contents);
        }

        void validateInputs(Map<String, Class<?>> schema) {
            schema.forEach((key, type) -> {
                if (!type.isInstance(inputs.get(key)))
                    throw new IllegalArgumentException("Expected input " + key + " of type " + type.getName());
            });
        }

        Builder copy() {
            Builder copy = new Builder();
            copy.files.putAll(files);
            copy.inputs.putAll(inputs);
            copy.entry = entry;
            return copy;
        }

        public Builder entry(String path) {
            entry = validate(path);
            return this;
        }

        public Builder source(String path, String source) {
            return put("", path, source.getBytes(UTF_8));
        }

        public Builder file(String path, byte[] data) {
            return put("", path, data.clone());
        }

        /** Register one file under a package such as @local/report:1.0.0. Include typst.toml. */
        public Builder packageFile(String spec, String path, byte[] data) {
            if (spec.trim().isEmpty()) throw new IllegalArgumentException("Missing package spec");
            return put(spec, path, data.clone());
        }

        private Builder put(String root, String path, byte[] data) {
            Key key = new Key(root, validate(path));
            if ((base != null && base.files.containsKey(key)) || files.putIfAbsent(key, data) != null)
                throw new IllegalArgumentException("Duplicate file " + root + "/" + path);
            return this;
        }

        public CompileRequest build() { return new CompileRequest(this, false); }
    }
}
