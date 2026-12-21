package io.typstjava;

import java.util.List;

/** One caller-owned byte array per page in document order. SVG uses UTF-8. */
public final class PageResult {
    private final List<byte[]> pages;
    private final List<Diagnostic> warnings;

    public PageResult(List<byte[]> pages, List<Diagnostic> warnings) {
        this.pages = Snapshots.copy(pages);
        this.warnings = Snapshots.copy(warnings);
    }
    public List<byte[]> pages() { return pages; }
    public List<Diagnostic> warnings() { return warnings; }
}
