package io.typstjava;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.stream.Stream;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Read only explicitly selected roots. Virtual paths never map directly to host lookups. */
final class Resources {
    interface Sink { void accept(String path, byte[] bytes); }

    static boolean isFont(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(ttf|otf|ttc|otc)");
    }

    static void directory(Path root, boolean fonts, Sink sink) throws IOException {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw new IOException("Not a directory: " + root);
        try (Stream<Path> paths = Files.walk(root)) {
            Iterator<Path> files = paths.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).sorted().iterator();
            while (files.hasNext()) {
                Path file = files.next();
                String name = root.relativize(file).toString().replace(File.separatorChar, '/');
                if (!fonts || isFont(name)) sink.accept(name, Files.readAllBytes(file));
            }
        }
    }

    static byte[] read(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        for (int n; (n = in.read(block)) != -1;) {
            if (n > limit - data.size()) throw new IOException("Resource exceeds size limit");
            data.write(block, 0, n);
        }
        return data.toByteArray();
    }

    static void classpath(ClassLoader loader, String path, boolean fonts, Sink sink) throws IOException {
        String root = CompileRequest.validate(path.endsWith("/") ? path.substring(0,path.length()-1) : path);
        URL url = loader.getResource(root);
        if (url == null) throw new FileNotFoundException("Missing classpath directory " + root);
        if ("file".equals(url.getProtocol())) {
            try {
                directory(Paths.get(url.toURI()), fonts, sink);
            } catch (URISyntaxException e) {
                throw new IOException(e);
            }
        } else if ("jar".equals(url.getProtocol())) {
            JarURLConnection connection = (JarURLConnection)url.openConnection();
            connection.setUseCaches(false);
            String prefix = connection.getEntryName() + "/";
            try (JarFile jar = connection.getJarFile()) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (entry.isDirectory() || !entry.getName().startsWith(prefix)) continue;
                    String relative = entry.getName().substring(prefix.length());
                    if (fonts && !isFont(relative)) continue;
                    try (InputStream stream = jar.getInputStream(entry)) {
                        sink.accept(relative, read(stream,Integer.MAX_VALUE));
                    }
                }
            }
        } else {
            throw new IOException("Unsupported classpath URL " + url);
        }
    }

    static List<Path> systemFontRoots() {
        String os = System.getProperty("os.name");
        Path home = Paths.get(System.getProperty("user.home"));
        if (os.startsWith("Windows")) return Arrays.asList(
                Paths.get(System.getenv().getOrDefault("WINDIR","C:\\Windows"), "Fonts"),
                home.resolve("AppData/Local/Microsoft/Windows/Fonts"));
        if (os.startsWith("Mac")) return Arrays.asList(Paths.get("/Library/Fonts"),
                Paths.get("/System/Library/Fonts"), home.resolve("Library/Fonts"));
        return Arrays.asList(Paths.get("/usr/share/fonts"), Paths.get("/usr/local/share/fonts"),
                home.resolve(".fonts"), home.resolve(".local/share/fonts"));
    }
}
