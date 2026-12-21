package io.typstjava;

import java.io.*;
import java.net.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoaderTest {
    private URL endpoint(int status) throws Exception {
        return new URL(null, "https://example.invalid/report", new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                return new HttpURLConnection(url) {
                    @Override public void connect() { }
                    @Override public void disconnect() { }
                    @Override public boolean usingProxy() { return false; }
                    @Override public int getResponseCode() {
                        assertFalse(getInstanceFollowRedirects());
                        return status;
                    }
                    @Override public InputStream getInputStream() {
                        assertEquals(200, status);
                        return new ByteArrayInputStream(new byte[]{65});
                    }
                };
            }
        });
    }

    @Test void httpsLoaderRejectsRedirectsAndCredentials() throws Exception {
        CompileRequest.Builder builder = CompileRequest.builder();
        ResourceLoader.url("main.typ", endpoint(200)).load(builder);
        assertArrayEquals(new byte[]{65}, builder.sourceBytes("main.typ"));
        assertThrows(IOException.class, () -> ResourceLoader.url("x", endpoint(302)).load(builder));
        assertThrows(IllegalArgumentException.class,
                () -> ResourceLoader.url("x", new URL("https://name@example.invalid/file")));
    }

    @Test void fontProvidersNeedNoAliases() {
        FontProvider provider = () -> new ByteArrayInputStream(new byte[0]);
        assertTrue(provider.aliases().isEmpty());
    }
}
