package io.typstjava;

import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CompilerIT {
    static TypstEngine engine;
    @BeforeAll static void open() { engine = TypstEngine.builder().build(); }
    @AfterAll static void close() { if (engine != null) engine.close(); }

    static String text(byte[] pdf) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument doc = Loader.loadPDF(pdf)) {
            assertEquals(1, doc.getNumberOfPages());
            return new PDFTextStripper().getText(doc).trim();
        }
    }

    @Test void targetsJava8() throws Exception {
        try (java.io.DataInputStream in = new java.io.DataInputStream(Typst.class.getResourceAsStream("Typst.class"))) {
            assertEquals(0xcafebabe, in.readInt());
            in.readUnsignedShort();
            assertEquals(52, in.readUnsignedShort());
        }
    }

    @Test void packagedApi() throws Exception {
        assertTrue(Typst.class.getResource("Typst.class").toString().startsWith("jar:"));
        assertEquals("Hello", text(Typst.compilePdf("= Hello")));
    }

    @Test void nestedProject() throws Exception {
        byte[] json = "{\"customer\":\"#panic()\"}".getBytes(UTF_8);
        CompileRequest.Builder builder = CompileRequest.builder().entry("src/start.typ")
                .source("src/start.typ", "#include \"../标题.typ\"\n#json(\"data.json\").customer")
                .source("标题.typ", "= Invoice")
                .file("src/data.json", json);
        Arrays.fill(json, (byte) 0);
        CompileRequest request = builder.build();
        PdfResult pdf = engine.compilePdf(request);
        String output = text(pdf.bytes());
        assertTrue(output.contains("Invoice") && output.contains("#panic()"), output);
        assertTrue(pdf.warnings().isEmpty());
    }

    @Test void chineseFont() throws Exception {
        String custom = System.getenv("TYPST_TEST_FONT");
        Path font = Paths.get(custom == null || custom.isEmpty()
                ? "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc" : custom);
        if (custom == null || custom.isEmpty()) Assumptions.assumeTrue(Files.exists(font));
        byte[] data = Files.readAllBytes(font);
        TypstEngine.Builder builder = TypstEngine.builder().addFont(data);
        Arrays.fill(data, (byte) 0);
        try (TypstEngine chinese = builder.build()) {
            PdfResult pdf = chinese.compilePdf(CompileRequest.of("#set text(font: \"Noto Sans CJK SC\")\n客户张三"));
            assertTrue(pdf.warnings().isEmpty(), pdf.warnings().toString());
            assertEquals("客户张三", text(pdf.bytes()));
        }
    }

    @Test void offlinePackage() throws Exception {
        String spec = "@local/report:1.0.0";
        CompileRequest request = CompileRequest.builder()
                .source("main.typ", "#import \"" + spec + "\": title\n#title")
                .packageFile(spec, "typst.toml", "[package]\nname = \"report\"\nversion = \"1.0.0\"\nentrypoint = \"lib.typ\"\n".getBytes(UTF_8))
                .packageFile(spec, "lib.typ", "#let title = [Report]".getBytes(UTF_8))
                .build();
        assertEquals("Report", text(engine.compilePdf(request).bytes()));
    }

    @Test void imageAndPages() throws Exception {
        String template = "#set page(width: 80pt, height: 60pt, margin: 0pt)\n"
                + "#image(\"logo.svg\", width: 80pt)\n#pagebreak()\nSecond\n";
        String logo = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"80\" height=\"50\">"
                + "<rect width=\"80\" height=\"50\" fill=\"red\"/></svg>";
        CompileRequest request = CompileRequest.builder().source("main.typ", template)
                .file("logo.svg", logo.getBytes(UTF_8)).build();
        List<byte[]> png = engine.compilePng(request).pages();
        assertEquals(2, png.size());
        java.awt.image.BufferedImage first = ImageIO.read(new ByteArrayInputStream(png.get(0)));
        assertEquals(160, first.getWidth());
        assertEquals(120, first.getHeight());
        assertEquals(0xffff0000, first.getRGB(30,30));
        List<byte[]> svg = engine.compileSvg(request).pages();
        assertEquals(2, svg.size());
        for (byte[] page : svg) {
            org.w3c.dom.Document xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(page));
            assertEquals("svg", xml.getDocumentElement().getTagName());
        }
        try (org.apache.pdfbox.pdmodel.PDDocument pdf = Loader.loadPDF(engine.compilePdf(request).bytes())) {
            assertEquals(2, pdf.getNumberOfPages());
        }
    }

    @Test void locationAndTrace() {
        CompileRequest req = CompileRequest.builder().source("main.typ", "#include \"lib.typ\"")
                .source("lib.typ", "Heading\r\n中文😀 #missing").build();
        TypstCompileException e = assertThrows(TypstCompileException.class, () -> engine.compilePdf(req));
        Diagnostic d = e.diagnostics().get(0);
        assertEquals("lib.typ", d.file());
        assertEquals(2, d.line());
        assertEquals(7, d.column());
        assertEquals(2, d.endLine());
        assertTrue(d.message().contains("missing"));
        assertEquals(14, d.endColumn());
        assertFalse(d.trace().isEmpty());
        assertTrue(e.getMessage().contains("missing"));
    }

    @Test void warnings() {
        PdfResult result = engine.compilePdf(CompileRequest.of("#set text(font: \"NoSuchFontXYZ\")\nTest"));
        assertEquals(Diagnostic.Severity.WARNING, result.warnings().get(0).severity());
    }

    @ParameterizedTest
    @ValueSource(strings={"#read(\"/etc/passwd\")", "#read(\"../outside\")", "#import \"@preview/example:0.1.0\": *",
            "#include \"absent.typ\"", "#let = ", "#image(\"notfound.png\")"})
    void rejectedTemplates(String source) {
        TypstCompileException e = assertThrows(TypstCompileException.class, () -> engine.compilePdf(CompileRequest.of(source)));
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR));
    }

    @Test void malformedInputs() {
        assertThrows(IllegalArgumentException.class, () -> TypstEngine.builder().addFont(new byte[3]).build());
        CompileRequest bad = CompileRequest.builder().file("main.typ", new byte[]{-1}).build();
        assertThrows(TypstCompileException.class, () -> engine.compilePdf(bad));
        CompileRequest huge = CompileRequest.of("#set page(width: 50000pt)\nBig");
        assertThrows(TypstCompileException.class, () -> engine.compilePng(huge));
    }

    @Test void oneRequestCannotSeeEarlierPackageFiles() {
        String spec = "@local/secret:1.0.0";
        String source = "#import \"" + spec + "\": value\n#value";
        CompileRequest request = CompileRequest.builder()
                .source("main.typ", source)
                .packageFile(spec, "typst.toml", "[package]\nname = \"secret\"\nversion = \"1.0.0\"\nentrypoint = \"lib.typ\"\n".getBytes(UTF_8))
                .packageFile(spec, "lib.typ", "#let value = 42".getBytes(UTF_8))
                .build();
        assertDoesNotThrow(() -> engine.compilePdf(request));
        assertThrows(TypstCompileException.class, () -> engine.compilePdf(CompileRequest.of(source)));
    }

    @Test void malformedPackageSpec() {
        CompileRequest request = CompileRequest.builder().source("main.typ", "Hi")
                .packageFile("broken", "lib.typ", new byte[0]).build();
        assertThrows(IllegalArgumentException.class, () -> engine.compilePdf(request));
    }

    @Test void independentResultBuffers() throws Exception {
        CompileRequest request = CompileRequest.of("Again");
        PdfResult result = engine.compilePdf(request);
        Arrays.fill(result.bytes(), (byte) 0);
        assertEquals("Again", text(engine.compilePdf(request).bytes()));
    }

    @Test void failedRequestRetainsWarning() {
        CompileRequest request = CompileRequest.of("#set text(font: \"NoSuchFontXYZ\")\n#missing");
        TypstCompileException e = assertThrows(TypstCompileException.class, () -> engine.compilePdf(request));
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING));
        assertTrue(e.getMessage().startsWith("ERROR"));
    }
}
