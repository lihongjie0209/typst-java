package io.typstjava;

import com.fasterxml.jackson.databind.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExtensionsIT {
    public static class Invoice {
        public int getTotalCost() { return 42; }
    }

    @Test void jacksonNamingAndMicrometer() throws Exception {
        ObjectMapper mapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try (TypstEngine engine = TypstEngine.builder().loader(b -> b.source("a", "#sys.inputs.data.total_cost")).build()) {
            new TypstMetrics(engine,"orders").bindTo(registry);
            Object order = JacksonInputs.convert(mapper, new Invoice());
            assertEquals("42", CompilerIT.text(engine.load("a").render(order).pdf()));
            assertEquals(1,registry.get("typst.compile").tag("engine","orders").functionCounter().count());
            assertEquals(1,registry.get("typst.exports").functionCounter().count());
            assertTrue(registry.get("typst.source.bytes").gauge().value() > 0);
            assertTrue(registry.get("typst.compile.mean.seconds").gauge().value() > 0);
            assertEquals(1,registry.get("typst.cache.hits").functionCounter().count());
            assertEquals(1,registry.get("typst.cache.misses").functionCounter().count());
            assertEquals(0,registry.get("typst.compile.failures").functionCounter().count());
            assertEquals(0,registry.get("typst.export.failures").functionCounter().count());
        } finally {
            registry.close();
        }
    }

    @Test void chineseSpiAndCoverage() throws Exception {
        try (TypstEngine engine = TypstEngine.builder().discoverFonts()
                .defaultFont("思源黑体","Libertinus Serif").build();
             TypstEngine second = TypstEngine.builder().discoverFonts().defaultFont("Noto Sans CJK SC").build()) {
            assertTrue(engine.fonts().contains("思源黑体"));
            assertTrue(engine.statistics().getFontBytes() > 16000000);
            assertTrue(second.coverage("Noto Sans CJK SC").get('中'));
            assertFalse(engine.coverage("Libertinus Serif").get('中'));
            assertArrayEquals(new int[]{'中'}, engine.missingGlyphs("AA中中\n", "Libertinus Serif"));
            assertEquals(0, engine.missingGlyphs("中文ABC").length);
            assertThrows(IllegalArgumentException.class, () -> engine.coverage("invalid"));
            CompileRequest request = CompileRequest.builder().source("main.typ","#sys.inputs.name")
                    .data("name","中文发票").build();
            PdfResult result = engine.compilePdf(request);
            assertTrue(result.warnings().isEmpty(), result.warnings().toString());
            assertEquals("中文发票", CompilerIT.text(result.bytes()));
            assertEquals("中文", CompilerIT.text(second.compilePdf(CompileRequest.of("中文")).bytes()));
        }
        assertThrows(IllegalArgumentException.class, () -> TypstEngine.builder().defaultFont("absent").build());
    }
}
