package io.typstjava;

import java.io.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BindingIT {
    public static class Customer {
        private final String name;
        Customer(String name) { this.name = name; }
        public String getName() { return name; }
        public boolean isVip() { return true; }
    }

    @Test void typedInputsAndSnapshots() throws Exception {
        Map<String,Object> order = new LinkedHashMap<>();
        order.put("customer",new Customer("#panic()"));
        order.put("price",new BigDecimal("12.34567890123456789"));
        order.put("big",new BigInteger("9223372036854775808"));
        order.put("day",LocalDate.of(2026,3,1));
        order.put("time",LocalDateTime.of(2025,1,1,12,34,56));
        order.put("list",Arrays.asList(false, null, 'X', DayOfWeek.MONDAY));
        order.put("numbers",new int[]{1,2});
        order.put("scalar",Arrays.asList(1.5,1.5f,(byte)1,(short)2,3L));
        CompileRequest req = CompileRequest.builder().source("main.typ",
                "#let o = sys.inputs.order\n"
                + "#assert(o.customer.vip and o.numbers.at(1) == 2)\n"
                + "#assert(o.list == (false, none, \"X\", \"MONDAY\"))\n"
                + "#assert(o.scalar == (1.5, 1.5, 1, 2, 3))\n"
                + "#assert(o.price == decimal(\"12.34567890123456789\"))\n"
                + "#assert(o.big == decimal(\"9223372036854775808\"))\n"
                + "#assert(o.time.second() == 56 and o.day.month() == 3)\n"
                + "#o.customer.name").data("order",order).build();
        order.clear();
        try (TypstEngine engine = TypstEngine.builder().build()) {
            assertEquals("#panic()",CompilerIT.text(engine.compilePdf(req).bytes()));
        }
    }

    @Test void repeatedTemplateChangesOnlyData() throws Exception {
        try (TypstEngine engine = TypstEngine.builder()
                .loader(b -> b.source("main.typ", "#sys.inputs.order.name #read(\"note\")")).build()) {
            for (String name : Arrays.asList("John","Bill","Sam")) {
                RenderRequest request = engine.render("main.typ").data("order", new Customer(name))
                        .file("note", new byte[]{65});
                assertEquals(name+" A", CompilerIT.text(request.pdf()));
            }
            assertEquals(2,engine.statistics().getCacheHits());
            try (TypstDocument doc = engine.render("main.typ").data("order",new Customer("Ben"))
                    .file("note",new byte[]{66}).compile()) {
                assertEquals("Ben B",CompilerIT.text(doc.toPdf()));
            }
            assertThrows(IllegalArgumentException.class,() -> engine.render("missing.typ").pdf());
        }
    }

    @Test void fontsAndAliases() {
        try (TypstEngine engine = TypstEngine.builder().fontAlias("Body","Libertinus Serif").build()) {
            FontCatalog fonts = engine.fonts();
            assertTrue(fonts.contains("BODY"));
            assertFalse(fonts.contains("miss"));
            assertTrue(fonts.list().contains("Libertinus Serif"));
            assertTrue(engine.compilePdf(CompileRequest.of("#set text(font: \"Body\")\nHi")).warnings().isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> TypstEngine.builder().fontAlias("X","unknown-font").build());
    }
}
