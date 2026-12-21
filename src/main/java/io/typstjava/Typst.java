package io.typstjava;

/** Convenience API using a shared engine with embedded fonts. */
public final class Typst {
    private Typst() {}
    private static final class Shared {
        static final TypstEngine ENGINE = TypstEngine.builder().build();
    }
    public static byte[] compilePdf(String source) {
        return Shared.ENGINE.compilePdf(CompileRequest.of(source)).bytes();
    }
}
