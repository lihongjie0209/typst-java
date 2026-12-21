package io.typstjava;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.math.BigInteger;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import static java.nio.charset.StandardCharsets.US_ASCII;

final class NativeLoader {
    static String platform(String os, String arch) {
        String name;
        if (os.startsWith("Windows")) name = "windows";
        else if (os.startsWith("Mac")) name = "macos";
        else if (os.equals("Linux")) name = "linux";
        else throw new UnsatisfiedLinkError("Unsupported OS " + os);
        switch (arch) {
            case "x86_64": case "amd64": return name + "-x86_64";
            case "arm64": case "aarch64": return name + "-aarch64";
            default: throw new UnsatisfiedLinkError("Unsupported architecture " + arch);
        }
    }

    static void checkAbi(int actual) {
        if (actual != 3) throw new UnsatisfiedLinkError("Expected Typst JNI ABI 3, got " + actual);
    }

    static InputStream resource(String name) {
        InputStream stream = NativeLoader.class.getResourceAsStream(name);
        if (stream == null) throw new UnsatisfiedLinkError("Missing " + name + ". Add the matching typst-java platform JAR.");
        return stream;
    }

    static void verify(Path file, String expected) throws IOException, NoSuchAlgorithmException {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = stream.read(buffer)) != -1;) hash.update(buffer, 0, n);
        }
        if (expected == null || !String.format(Locale.ROOT, "%064x", new BigInteger(1, hash.digest())).equals(expected.trim()))
            throw new UnsatisfiedLinkError("SHA-256 mismatch for " + file);
    }

    static void load() {
        String explicit = System.getProperty("typst.native.path");
        if (explicit != null) {
            System.load(explicit);
            return;
        }
        String platform = platform(System.getProperty("os.name"), System.getProperty("os.arch"));
        String lib = System.mapLibraryName("typst_java");
        String path = "/native/" + platform + "/" + lib;
        try (InputStream binary = resource(path);
             BufferedReader checksum = new BufferedReader(new InputStreamReader(resource(path + ".sha256"), US_ASCII))) {
            Path dir = Files.createTempDirectory("typst-java-");
            dir.toFile().deleteOnExit();
            Path file = dir.resolve(lib);
            Files.copy(binary, file);
            file.toFile().deleteOnExit();
            verify(file, checksum.readLine());
            System.load(file.toAbsolutePath().toString());
        } catch (IOException | NoSuchAlgorithmException e) {
            UnsatisfiedLinkError failure = new UnsatisfiedLinkError("Cannot load Typst JNI for " + platform);
            failure.initCause(e);
            throw failure;
        }
    }
}
