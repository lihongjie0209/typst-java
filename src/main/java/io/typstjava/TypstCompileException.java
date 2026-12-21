package io.typstjava;

import java.util.List;

/** Failed compilation or export, including all warnings and errors. */
public final class TypstCompileException extends RuntimeException {
    private final List<Diagnostic> diagnostics;
    TypstCompileException(Diagnostic firstError, List<Diagnostic> diagnostics) {
        super(firstError.toString());
        this.diagnostics = Snapshots.copy(diagnostics);
    }
    public List<Diagnostic> diagnostics() { return diagnostics; }
}
