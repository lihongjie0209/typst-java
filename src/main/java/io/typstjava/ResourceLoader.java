package io.typstjava;

import java.io.*;
import java.net.*;
import java.sql.*;
import javax.sql.DataSource;

/** Populate the project during engine construction and explicit template reload. */
@FunctionalInterface
public interface ResourceLoader {
    void load(CompileRequest.Builder project) throws IOException;

    /** Read a trusted, application-configured HTTPS or file URL without following redirects. */
    static ResourceLoader url(String path, URL url) {
        CompileRequest.validate(path);
        if (!("https".equals(url.getProtocol()) || "file".equals(url.getProtocol())) || url.getUserInfo() != null)
            throw new IllegalArgumentException("Expected HTTPS or file URL without credentials");
        return project -> {
            URLConnection connection = url.openConnection();
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(30000);
            if (connection instanceof HttpURLConnection) {
                HttpURLConnection http = (HttpURLConnection)connection;
                http.setInstanceFollowRedirects(false);
                if (http.getResponseCode() != 200) {
                    http.disconnect();
                    throw new IOException("Unable to load " + path);
                }
            }
            try (InputStream input = connection.getInputStream()) {
                project.file(path, Resources.read(input, 32 * 1024 * 1024));
            }
        };
    }

    /** Query must return virtual path and binary content in that order. */
    static ResourceLoader jdbc(DataSource source, String query, Object... arguments) {
        Object[] params = arguments.clone();
        return project -> {
            try (Connection connection = source.getConnection();
                 PreparedStatement statement = connection.prepareStatement(query)) {
                for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String path = rows.getString(1);
                        try (InputStream stream = rows.getBinaryStream(2)) {
                            if (path == null || stream == null) throw new IOException("Missing path or content");
                            project.file(path, Resources.read(stream, 32 * 1024 * 1024));
                        }
                    }
                }
            } catch (SQLException error) {
                throw new IOException("Cannot load template query", error);
            }
        };
    }
}
