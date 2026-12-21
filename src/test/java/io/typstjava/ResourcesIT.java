package io.typstjava;

import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ResourcesIT {
    @TempDir Path temp;
    private static final String SPEC = "@local/report:1.2.3";
    private static final String MANIFEST = "[package]\nname=\"report\"\nversion=\"1.2.3\"\nentrypoint=\"lib.typ\"\n";
    private static final String LIB = "#let title = [Package]";
    private static final String TEMPLATE = "#import \"" + SPEC + "\": title\n#title";

    @Test void directorySnapshotAndPackage() throws Exception {
        Path pkg = Files.createDirectory(temp.resolve("pkg"));
        Files.write(pkg.resolve("typst.toml"),MANIFEST.getBytes(UTF_8));
        Files.write(pkg.resolve("lib.typ"),LIB.getBytes(UTF_8));
        Path templates = Files.createDirectory(temp.resolve("templates"));
        Files.write(templates.resolve("main.typ"),TEMPLATE.getBytes(UTF_8));
        try (TypstEngine engine = TypstEngine.builder().packageDirectory(SPEC,pkg).templateRoot(templates).build()) {
            Files.delete(templates.resolve("main.typ"));
            assertEquals("Package",CompilerIT.text(engine.render("main.typ").pdf()));
        }
        assertThrows(UncheckedIOException.class,() -> TypstEngine.builder().templateRoot(temp.resolve("missing")).build());
        assertThrows(IllegalArgumentException.class,() -> TypstEngine.builder().loader(b -> b.source("a",""))
                .loader(b -> b.source("a","")).build());
    }

    @Test void classpathDirectoryAndJar() throws Exception {
        Path templates = Files.createDirectory(temp.resolve("project"));
        Files.write(templates.resolve("main.typ"),"Directory".getBytes(UTF_8));
        Path jar = temp.resolve("resources.jar");
        try (JarOutputStream stream = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String name : Arrays.asList("views/","views/main.typ","other.typ","fonts/","fonts/ignore.txt")) {
                stream.putNextEntry(new JarEntry(name));
                if (!name.endsWith("/")) stream.write("Jar".getBytes(UTF_8));
                stream.closeEntry();
            }
        }
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader cl = new URLClassLoader(new URL[]{temp.toUri().toURL(),jar.toUri().toURL()},null)) {
            Thread.currentThread().setContextClassLoader(cl);
            try (TypstEngine engine = TypstEngine.builder().classpathRoot("project/").build()) {
                assertEquals("Directory",CompilerIT.text(engine.render("main.typ").pdf()));
            }
            try (TypstEngine engine = TypstEngine.builder().classpathRoot("views")
                    .classpathFonts("fonts").fontDirectory(templates).build()) {
                assertEquals("Jar",CompilerIT.text(engine.render("main.typ").pdf()));
                assertThrows(IllegalArgumentException.class,() -> engine.render("other.typ").pdf());
            }
            assertThrows(UncheckedIOException.class,() -> TypstEngine.builder().classpathRoot("unknown").build());
        } finally {
            Thread.currentThread().setContextClassLoader(before);
        }
    }

    private static byte[] tar(String... files) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(new GZIPOutputStream(data))) {
            for (int i=0; i<files.length; i+=2) {
                byte[] content = files[i+1].getBytes(UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry(files[i]);
                entry.setSize(content.length);
                out.putArchiveEntry(entry);
                out.write(content);
                out.closeArchiveEntry();
            }
        }
        return data.toByteArray();
    }
    private static String digest(byte[] bytes) throws Exception {
        return String.format("%064x",new BigInteger(1,MessageDigest.getInstance("SHA-256").digest(bytes)));
    }
    private static void render(ResourceLoader loader) throws Exception {
        try (TypstEngine engine = TypstEngine.builder().loader(loader)
                .loader(b -> b.source("test.typ",TEMPLATE)).build()) {
            assertEquals("Package",CompilerIT.text(engine.render("test.typ").pdf()));
        }
    }

    @Test void pinnedOfflinePackages() throws Exception {
        Path cache = temp.resolve("cache");
        Path archive = Files.createDirectory(temp.resolve("local")).resolve("report-1.2.3.tar.gz");
        PackageRepository repo = PackageRepository.at(temp.toUri(),cache);
        byte[] bytes = tar("./typst.toml",MANIFEST,"lib.typ",LIB);
        String sha = digest(bytes);
        Files.write(archive,bytes);
        ResourceLoader offline = PackageRepository.offline(cache).require(SPEC,sha);
        assertThrows(UncheckedIOException.class,() -> render(offline));
        assertThrows(UncheckedIOException.class,() -> render(repo.require(SPEC,digest(new byte[0]))));
        render(repo.require(SPEC,sha));
        Files.delete(archive);
        render(offline);
        Files.write(cache.resolve(sha+".tar.gz"),new byte[]{0});
        assertThrows(UncheckedIOException.class,() -> render(offline));
        assertThrows(IllegalArgumentException.class,() -> repo.require("@local/report:latest",sha));
        assertThrows(IllegalArgumentException.class,() -> repo.require(SPEC,"bad"));
        assertThrows(IllegalArgumentException.class,() -> PackageRepository.at(URI.create("http://localhost/"),cache));
        assertThrows(IllegalArgumentException.class,() -> PackageRepository.at(URI.create("https://localhost"),cache));
        assertThrows(IllegalArgumentException.class,() -> PackageRepository.at(URI.create("https://user@localhost/"),cache));
    }

    @Test void malformedResources() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> NativeBridge.unpack(tar("../out","oops")));
        assertThrows(IllegalArgumentException.class, () -> NativeBridge.unpack(new byte[]{1}));
        byte[] bytes = tar("lib.typ",LIB);
        Files.write(temp.resolve(digest(bytes)+".tar.gz"),bytes);
        assertThrows(UncheckedIOException.class,() -> render(PackageRepository.offline(temp).require(SPEC,digest(bytes))));
        assertThrows(IOException.class, () -> Resources.read(new ByteArrayInputStream(bytes),1));
        assertFalse(Resources.systemFontRoots().isEmpty());
        assertTrue(Resources.isFont("Noto.TTC"));
    }
}
