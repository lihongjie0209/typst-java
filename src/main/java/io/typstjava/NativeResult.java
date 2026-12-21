package io.typstjava;

import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class NativeResult {
    static RuntimeException translate(RuntimeException e) {
        if (e instanceof IllegalArgumentException || e instanceof IllegalStateException ||
            e instanceof TypstCompileException || e instanceof TypstNativeException) return e;
        return new TypstNativeException("Native compiler failed", e);
    }

    private static String string(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) throw new EOFException();
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, UTF_8);
    }

    private static List<String> strings(DataInputStream in) throws IOException {
        List<String> values = new ArrayList<String>();
        for (int count = in.readInt(); count > 0; count--) values.add(string(in));
        return values;
    }

    static PageResult decode(byte[][] rows) {
        List<Diagnostic> diagnostics = new ArrayList<Diagnostic>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(rows[0]))) {
            for (int count = in.readInt(); count > 0; count--) {
                Diagnostic.Severity severity = in.readBoolean() ? Diagnostic.Severity.ERROR : Diagnostic.Severity.WARNING;
                diagnostics.add(new Diagnostic(severity, string(in), string(in),
                        in.readInt(), in.readInt(), in.readInt(), in.readInt(), strings(in), strings(in)));
            }
            if (in.available() != 0) throw new IOException("Trailing metadata");
        } catch (IOException e) {
            throw new TypstNativeException("Malformed diagnostics", e);
        }
        for (Diagnostic d : diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR)
                throw new TypstCompileException(d, diagnostics);
        }
        if (rows.length < 2) throw new TypstNativeException("Missing output", null);
        return new PageResult(Arrays.asList(rows).subList(1, rows.length), diagnostics);
    }
}
