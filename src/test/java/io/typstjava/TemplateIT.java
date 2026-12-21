package io.typstjava;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import javax.tools.ToolProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class TemplateIT {
    @TempDir Path temp;

    @Test void checksSchemaAndReloadsAtomically() throws Exception {
        Path source = temp.resolve("main.typ");
        Files.write(source, "Old #sys.inputs.data".getBytes(UTF_8));
        try (TypstEngine engine = TypstEngine.builder().templateRoot(temp).build()) {
            assertThrows(IllegalArgumentException.class, () -> engine.load("absent"));
            TypstTemplate template = engine.load("main.typ").require("data", String.class);
            assertTrue(template.check().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> template.require("", String.class));
            assertThrows(IllegalArgumentException.class, () -> template.render().pdf());
            assertThrows(IllegalArgumentException.class, () -> template.render(123).pdf());
            RenderRequest held = template.render("A");
            Files.write(source, "New #std.sys.inputs.data".getBytes(UTF_8));
            template.reload();
            assertEquals("Old A", CompilerIT.text(held.pdf()));
            assertEquals("New B", CompilerIT.text(template.render("B").pdf()));
            Files.write(source, "Bad #let x = (".getBytes(UTF_8));
            TypstCompileException error = assertThrows(TypstCompileException.class, template::reload);
            Diagnostic problem = error.diagnostics().get(0);
            assertTrue(problem.format("Bad #let x = (").contains("^"));
            assertEquals("New C", CompilerIT.text(template.render("C").pdf()));
            assertEquals("Old D", CompilerIT.text(engine.render("main.typ").data("data","D").pdf()));
        }
    }

    @Test void projectIsolationAndDependencies() throws Exception {
        try (TypstEngine engine = TypstEngine.builder().loader(b -> b.source("main.typ",
                "#include \"title.typ\"\n#read(\"body.txt\")").source("title.typ","Title")
                .source("ignored.typ","Unused")).build()) {
            assertTrue(engine.statistics().getProjectBytes() > 0);
            assertThrows(IllegalArgumentException.class, () -> engine.render("main.typ").file("title.typ", new byte[0]));
            assertThrows(TypstCompileException.class, () -> engine.compile(CompileRequest.of("#include \"title.typ\"")));
            try (TypstDocument doc = engine.load("main.typ").render()
                    .stream("body.txt", new ByteArrayInputStream("Body".getBytes(UTF_8))).compile()) {
                assertEquals(Arrays.asList("body.txt","main.typ","title.typ"), doc.dependencies());
                assertTrue(CompilerIT.text(doc.toPdf()).contains("Body"));
            }
        }
    }

    @Test void standaloneStreamsAndUrls() throws Exception {
        Path path = temp.resolve("test.typ");
        Files.write(path, "Stream".getBytes(UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Typst.render(path.toString()).writePdf(out);
        assertEquals("Stream", CompilerIT.text(out.toByteArray()));
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader cl = new URLClassLoader(new URL[]{temp.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(cl);
            assertEquals("Stream", CompilerIT.text(Typst.render("classpath:test.typ").pdf()));
            assertThrows(FileNotFoundException.class, () -> Typst.render("classpath:absent.typ"));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
        assertThrows(IllegalArgumentException.class, () -> ResourceLoader.url("x",new URL("http://example.org")));
        try (TypstEngine engine = TypstEngine.builder().loader(ResourceLoader.url("main.typ", path.toUri().toURL())).build()) {
            assertEquals("Stream", CompilerIT.text(engine.render("main.typ").pdf()));
        }
    }

    @Test void databaseLoader() throws Exception {
        JdbcDataSource db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:templates");
        ResourceLoader query = ResourceLoader.jdbc(db,"select 'main.typ', cast(? as varbinary)", "SQL".getBytes(UTF_8));
        try (TypstEngine engine = TypstEngine.builder().loader(query).build()) {
            assertEquals("SQL", CompilerIT.text(engine.load("main.typ").render().pdf()));
        }
        assertThrows(UncheckedIOException.class, () -> TypstEngine.builder()
                .loader(ResourceLoader.jdbc(db, "select * from missing")).build());
    }

    @Test void recordWhenSupported() throws Exception {
        try {
            Class.forName("java.lang.Record");
        } catch (ClassNotFoundException java8) {
            assertThrows(IllegalArgumentException.class, () -> InputEncoder.encode(Collections.singletonMap("x", new Object())));
            return;
        }
        Path file = temp.resolve("Order.java");
        Files.write(file, "public record Order(String name) {}".getBytes(UTF_8));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, file.toString()));
        try (URLClassLoader cl = new URLClassLoader(new URL[]{temp.toUri().toURL()});
             TypstEngine engine = TypstEngine.builder().loader(b -> b.source("a", "#sys.inputs.data.name")).build()) {
            Object record = cl.loadClass("Order").getConstructor(String.class).newInstance("Record");
            assertEquals("Record", CompilerIT.text(engine.load("a").render(record).pdf()));
        }
    }
}
