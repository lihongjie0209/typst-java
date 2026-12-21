package io.typstjava;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DocumentIT {
    private static final CompileRequest REPORT = CompileRequest.of(
            "#set page(width: 200pt, height: 250pt, margin: 10pt)\n"
            + "= First <start>\n#metadata((amount: 42,)) <order>\n"
            + "#pagebreak()\n== Second");

    @Test void oneLayoutMultipleFormatsAndQueries() throws Exception {
        try (TypstEngine engine = TypstEngine.builder().build();
             TypstDocument doc = engine.compile(REPORT)) {
            assertTrue(doc.warnings().isEmpty());
            assertEquals(2, doc.pageCount());
            assertEquals(200.0, doc.page(0).width());
            assertEquals(250.0, doc.page(0).height());
            assertThrows(IndexOutOfBoundsException.class, () -> doc.page(2));
            assertEquals(2, doc.toSvg().pages().size());
            assertEquals(2, doc.toPng().pages().size());
            assertTrue(doc.page(1).toSvg().contains("<svg"));
            byte[] png = doc.page(1).toPng(72);
            assertEquals(200, ImageIO.read(new ByteArrayInputStream(png)).getWidth());
            List<Heading> headings = doc.headings();
            assertEquals(2, headings.size());
            assertEquals("Second", headings.get(1).text());
            assertEquals(2, headings.get(1).level());
            assertEquals(2, headings.get(1).page());
            assertTrue(doc.query("heading").contains("First"));
            assertTrue(doc.query("<order>").contains("\"amount\":42"));
            assertEquals(doc.query("metadata"), doc.query("<order>"));
            assertEquals("[]", doc.query("<absent>"));
            assertEquals("[]",doc.query("figure"));
            assertThrows(IllegalArgumentException.class, () -> doc.query(" "));
            assertThrows(IllegalArgumentException.class, () -> doc.query("eval(1)"));
            assertThrows(IllegalArgumentException.class, () -> doc.query("<>"));
            assertEquals("Second", CompilerIT.text(doc.toPdf(PdfOptions.builder().pages(2,2).build())));
            try (PDDocument pdf = Loader.loadPDF(doc.toPdf())) {
                assertEquals(2, pdf.getNumberOfPages());
            }
            EngineStatistics stats = engine.statistics();
            assertEquals(1, stats.getCompileCount());
            assertEquals(6, stats.getExportCount());
            assertEquals(0, stats.getExportFailureCount());
        }
    }

    @Test void exportParameters() throws Exception {
        Instant date = Instant.parse("2024-01-01T00:00:00Z");
        PdfOptions options = PdfOptions.builder().standard(PdfStandard.PDF_1_6)
                .identifier("constant-id").creator("Testing").creationTime(date)
                .tagged(false).pretty(true).pages(1,1).build();
        try (TypstEngine engine = TypstEngine.builder().build();
             PDDocument pdf = Loader.loadPDF(engine.compilePdf(REPORT,options).bytes())) {
            assertEquals(1, pdf.getNumberOfPages());
            assertEquals(1.6, pdf.getVersion(), 0.01);
            assertEquals("Testing",pdf.getDocumentInformation().getCreator());
            assertEquals(date,pdf.getDocumentInformation().getCreationDate().toInstant());
            PngOptions png = PngOptions.builder().dpi(216).build();
            byte[] image = engine.compilePng(REPORT,png).pages().get(1);
            assertEquals(600,ImageIO.read(new ByteArrayInputStream(image)).getWidth());
        }
    }

    @Test void invalidOptionsAndArchivalPdf() throws Exception {
        try (TypstEngine engine = TypstEngine.builder().build();
             TypstDocument doc = engine.compile(CompileRequest.of("Report"))) {
            assertThrows(IllegalArgumentException.class, () -> doc.toPdf(PdfOptions.builder().pages(1,2).build()));
            assertThrows(IllegalArgumentException.class, () -> doc.toPdf(PdfOptions.builder()
                    .standard(PdfStandard.PDF_1_4).standard(PdfStandard.PDF_1_7).build()));
            assertThrows(IllegalArgumentException.class, () -> doc.toPdf(PdfOptions.builder()
                    .standard(PdfStandard.PDF_UA_1).tagged(false).build()));
            assertThrows(IllegalArgumentException.class, () -> doc.page(0).toPng(0));
            assertThrows(TypstCompileException.class, () -> doc.page(0).toPng(30000));
            assertEquals(5,engine.statistics().getExportFailureCount());
            byte[] archive = doc.toPdf(PdfOptions.builder().standard(PdfStandard.PDF_A_2B)
                    .creationTime(Instant.parse("2024-01-01T01:00:00Z")).build());
            assertTrue(new String(archive,StandardCharsets.ISO_8859_1).contains("pdfaid"));
            assertEquals("Report", CompilerIT.text(doc.toPdf()));
        }
    }

    @Test void concurrentExportAndIndependentLifetime() throws Exception {
        TypstEngine engine = TypstEngine.builder().build();
        TypstDocument doc = engine.compile(REPORT);
        engine.close();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i=0; i<16; i++) {
                int page = i%2+1;
                futures.add(workers.submit(() -> CompilerIT.text(doc.toPdf(
                        PdfOptions.builder().pages(page,page).build()))));
            }
            for (int i=0; i<16; i++)
                assertEquals(i%2==0?"First":"Second",futures.get(i).get(30,TimeUnit.SECONDS));
        } finally {
            workers.shutdownNow();
            doc.close();
            doc.close();
        }
        assertThrows(IllegalStateException.class,doc::toPdf);
        assertThrows(IllegalStateException.class,doc::headings);
        assertThrows(IllegalStateException.class,() -> doc.page(1).toSvg());
    }

    @Test void cacheTracksContentAndEvicts() throws Exception {
        try (TypstEngine engine = TypstEngine.builder().sourceCacheBytes(6).build()) {
            assertTrue(engine.statistics().getAverageDuration().isZero());
            for (String source : Arrays.asList("Test","Test","Next")) {
                assertEquals(source, CompilerIT.text(engine.compilePdf(CompileRequest.of(source)).bytes()));
            }
            EngineStatistics snapshot = engine.statistics();
            assertEquals(1,snapshot.getCacheHits());
            assertEquals(2,snapshot.getCacheMisses());
            assertEquals(1,snapshot.getCacheEvictions());
            assertEquals(4,snapshot.getCachedSourceBytes());
            assertEquals(1,snapshot.getCacheSize());
            assertFalse(snapshot.getAverageDuration().isZero());
            engine.clearCaches();
            assertEquals(0,engine.statistics().getCacheSize());
            assertEquals(1,snapshot.getCacheSize());
            assertThrows(TypstCompileException.class, () -> engine.compile(CompileRequest.of("#oops")));
            assertEquals(1,engine.statistics().getFailureCount());
        }
        try (TypstEngine engine = TypstEngine.builder().sourceCacheBytes(0).build()) {
            engine.compilePdf(REPORT);
            assertEquals(0,engine.statistics().getCacheSize());
        }
    }
}
