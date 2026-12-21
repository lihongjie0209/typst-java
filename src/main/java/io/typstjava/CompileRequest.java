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
    private final byte[] entry;
    private final byte[][] packages, paths, contents;

    private CompileRequest(Builder b) {
        if (!b.files.containsKey(new Key("", b.entry)))
            throw new IllegalArgumentException("Missing entry " + b.entry);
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

    byte[][] compile(long handle, int format) {
        return NativeBridge.compile(handle, format, entry, packages, paths, contents);
    }

    public static Builder builder() { return new Builder(); }

    public static CompileRequest of(String source) {
        return builder().source("main.typ", source).build();
    }

    private static String validate(String path) {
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
        private String entry = "main.typ";
        private Builder() {}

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
            if (files.putIfAbsent(new Key(root, validate(path)), data) != null)
                throw new IllegalArgumentException("Duplicate file " + root + "/" + path);
            return this;
        }

        public CompileRequest build() { return new CompileRequest(this); }
    }
}
