package io.typstjava;

import java.util.List;

/** A PDF with caller-owned bytes and immutable compiler warnings. */
public final class PdfResult {
    private final byte[] bytes;
    private final List<Diagnostic> warnings;

    public PdfResult(byte[] bytes, List<Diagnostic> warnings) {
        this.bytes = bytes;
        this.warnings = Snapshots.copy(warnings);
    }
    public byte[] bytes() { return bytes; }
    public List<Diagnostic> warnings() { return warnings; }
}
