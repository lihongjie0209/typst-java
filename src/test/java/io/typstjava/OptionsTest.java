package io.typstjava;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OptionsTest {
    public static final class Broken {
        public int getNumber() { throw new IllegalStateException(); }
    }

    @Test void invalidInputs() {
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        Object deep = "x";
        for (int i=0;i<65;i++) deep = Collections.singletonList(deep);
        for (Object value : Arrays.asList(cycle, deep, new Broken(), new Object(), Double.NaN,
                Float.POSITIVE_INFINITY, new BigDecimal("1e30"), new BigDecimal("1e-29"),
                new BigDecimal("12345678901234567890123456789123"), Collections.singletonMap(1,2))) {
            assertThrows(IllegalArgumentException.class, () -> CompileRequest.builder()
                    .source("main.typ","").data("key",value).build());
        }
        assertThrows(IllegalArgumentException.class, () -> CompileRequest.builder().data("",null));
        assertThrows(IllegalArgumentException.class, () -> CompileRequest.builder().data("a",null).data("a",null));
    }

    @Test void invalidOptions() {
        assertThrows(IllegalArgumentException.class, () -> PdfOptions.builder().pages(0,1));
        assertThrows(IllegalArgumentException.class, () -> PdfOptions.builder().pages(2,1));
        assertThrows(IllegalArgumentException.class, () -> PdfOptions.builder().tagged(true).pages(1,1).build());
        assertThrows(IllegalArgumentException.class, () -> PngOptions.builder().dpi(-1));
        assertThrows(IllegalArgumentException.class, () -> TypstEngine.builder().fontAlias("", "x"));
        assertThrows(IllegalArgumentException.class, () -> TypstEngine.builder().sourceCacheBytes(-1));
        assertTrue(NativeResult.translate(new RuntimeException()) instanceof TypstNativeException);
    }
}
