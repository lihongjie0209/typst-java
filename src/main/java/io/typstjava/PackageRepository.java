package io.typstjava;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.Locale;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Explicit, checksum-pinned package imports. No network calls during template evaluation. */
public final class PackageRepository {
    private static final Pattern SPEC = Pattern.compile("@([A-Za-z0-9_-]+)/([A-Za-z0-9_-]+):([0-9]+[.][0-9]+[.][0-9]+)");
    private static final int LIMIT = 32 * 1024 * 1024;
    private final URI base;
    private final Path cache;

    private PackageRepository(URI base, Path cache) {
        this.base = base;
        this.cache = cache.toAbsolutePath();
    }

    /** Repository layout is namespace/name-version.tar.gz. */
    public static PackageRepository at(URI base, Path cache) {
        if (!("https".equals(base.getScheme()) || "file".equals(base.getScheme())) ||
                !base.toString().endsWith("/") || base.getUserInfo() != null)
            throw new IllegalArgumentException("Use an HTTPS or file repository ending in /");
        return new PackageRepository(base,cache);
    }

    public static PackageRepository offline(Path cache) { return new PackageRepository(null, cache); }

    /** Resolve during engine construction. Repeat for each transitive dependency. */
    public ResourceLoader require(String spec, String sha256) {
        Matcher match = SPEC.matcher(spec);
        if (!match.matches() || !sha256.matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("Expected @namespace/name:x.y.z and SHA-256");
        String relative = match.group(1) + "/" + match.group(2) + "-" + match.group(3) + ".tar.gz";
        String pin = sha256.toLowerCase(Locale.ROOT);
        return project -> {
            byte[][] files = NativeBridge.unpack(resolve(relative,pin));
            boolean manifest = false;
            for (int i=0; i<files.length; i+=2) {
                String path = new String(files[i],UTF_8);
                manifest |= path.equals("typst.toml");
                project.packageFile(spec,path,files[i+1]);
            }
            if (!manifest) throw new IOException("Missing typst.toml in " + spec);
        };
    }

    private byte[] resolve(String relative, String pin) throws IOException {
        Path archive = cache.resolve(pin + ".tar.gz");
        if (Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
            try (InputStream stream = Files.newInputStream(archive)) {
                byte[] data = Resources.read(stream,LIMIT);
                verify(pin,data);
                return data;
            }
        }
        if (base == null) throw new FileNotFoundException("Package not cached: " + relative);
        URLConnection connection = base.resolve(relative).toURL().openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        if (connection instanceof HttpURLConnection)
            ((HttpURLConnection)connection).setInstanceFollowRedirects(false);
        byte[] data;
        try (InputStream stream = connection.getInputStream()) {
            data = Resources.read(stream,LIMIT);
        }
        verify(pin,data);
        Files.createDirectories(cache);
        Path temp = Files.createTempFile(cache,"download-", ".tmp");
        try {
            Files.write(temp,data);
            Files.move(temp,archive,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return data;
    }

    private static void verify(String pin, byte[] data) throws IOException {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(data);
            if (!String.format(Locale.ROOT,"%064x",new java.math.BigInteger(1,hash)).equals(pin))
                throw new IOException("Package SHA-256 mismatch");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
