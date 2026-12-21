package io.typstjava;

import java.io.*;
import java.nio.file.*;

/** Convenience API using a shared engine with embedded fonts. */
public final class Typst {
    private Typst() {}
    private static final class Shared {
        static final TypstEngine ENGINE = TypstEngine.builder().build();
    }
    /** Load one standalone template. Use an engine root for multi-file projects. */
    public static RenderRequest render(String location) throws IOException {
        if (location.startsWith("classpath:")) {
            String name = CompileRequest.validate(location.substring("classpath:".length()));
            try (InputStream input = Thread.currentThread().getContextClassLoader().getResourceAsStream(name)) {
                if (input == null) throw new FileNotFoundException(name);
                return render(input);
            }
        }
        try (InputStream input = Files.newInputStream(Paths.get(location))) {
            return render(input);
        }
    }

    public static RenderRequest render(InputStream source) throws IOException {
        return Shared.ENGINE.render("main.typ").stream("main.typ", source);
    }

    public static byte[] compilePdf(String source) {
        return Shared.ENGINE.compilePdf(CompileRequest.of(source)).bytes();
    }
}
