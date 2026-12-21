package io.typstjava;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiTest {
    @ParameterizedTest
    @ValueSource(strings={"", "/", "/absolute", "C:/file", "a\\b", "a//b", ".", "..", "a/../b", "a/.", "a/", "a\0b"})
    void rejectsAmbiguousPaths(String path) {
        assertThrows(IllegalArgumentException.class, () -> CompileRequest.builder().entry(path));
        assertThrows(IllegalArgumentException.class, () -> CompileRequest.builder().source(path, ""));
    }

    @Test void entryMustBelongToProject() {
        CompileRequest.Builder b = CompileRequest.builder().packageFile("@local/a:1.0.0", "main.typ", new byte[0]);
        assertThrows(IllegalArgumentException.class, b::build);
        assertThrows(IllegalArgumentException.class, () -> b.packageFile(" ", "a", new byte[0]));
        b.source("main.typ", "").build();
        assertThrows(IllegalArgumentException.class, () -> b.file("main.typ", new byte[0]));
    }

    @Test void diagnosticsAndListsAreSnapshots() {
        List<String> strings = new ArrayList<>(Arrays.asList("hint"));
        Diagnostic d = new Diagnostic(Diagnostic.Severity.WARNING, "message", "", 0,0,0,0,strings,strings);
        strings.clear();
        assertEquals(Arrays.asList("hint"), d.hints());
        assertEquals("WARNING message", d.toString());
        List<Diagnostic> list = new ArrayList<>(Arrays.asList(d));
        PdfResult pdf = new PdfResult(new byte[1], list);
        list.clear();
        assertEquals(Arrays.asList(d), pdf.warnings());
        assertThrows(UnsupportedOperationException.class, () -> pdf.warnings().clear());
    }

    @Test void platformMapping() {
        assertEquals("linux-x86_64", NativeLoader.platform("Linux", "amd64"));
        assertEquals("windows-x86_64", NativeLoader.platform("Windows 11","x86_64"));
        assertEquals("macos-aarch64", NativeLoader.platform("Mac OS X","arm64"));
        assertEquals("linux-aarch64", NativeLoader.platform("Linux","aarch64"));
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.platform("Other","amd64"));
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.platform("Linux","i386"));
    }

    @Test void badLibrariesAreRejected(@TempDir Path dir) throws Exception {
        Path file = Files.write(dir.resolve("test"), new byte[]{97,98,99});
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.verify(file,"bad"));
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.verify(file,null));
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.resource("/not-present.so"));
        assertThrows(UnsatisfiedLinkError.class, () -> NativeLoader.checkAbi(1));
    }

    @Test void malformedResponsesAreRejected() {
        for (byte[] metadata : Arrays.asList(new byte[0], new byte[4], new byte[5], new byte[]{0,0,0,1,0,0,0,0,5}))
            assertThrows(TypstNativeException.class, () -> NativeResult.decode(new byte[][]{metadata}));
    }
}
