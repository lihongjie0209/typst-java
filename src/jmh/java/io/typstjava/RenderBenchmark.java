package io.typstjava;

import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
public class RenderBenchmark {
    private TypstEngine engine;
    private TypstTemplate invoice;
    private int order;

    @Setup public void setup() {
        engine = TypstEngine.builder().loader(b -> b.source("invoice.typ",
                "= Invoice\nOrder number: #sys.inputs.data")).build();
        invoice = engine.load("invoice.typ");
    }

    @Benchmark public byte[] pdf() { return invoice.render(order++).pdf(); }
    @TearDown public void close() { engine.close(); }
}
