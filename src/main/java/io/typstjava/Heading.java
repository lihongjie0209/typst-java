package io.typstjava;

import java.nio.ByteBuffer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Document heading with a one-based physical page number (zero when unavailable). */
public final class Heading {
    private final int level, page;
    private final String text;
    Heading(byte[] row) {
        ByteBuffer data = ByteBuffer.wrap(row);
        level = data.getInt();
        page = data.getInt();
        text = new String(row, 8, row.length-8, UTF_8);
    }
    public int level() { return level; }
    public int page() { return page; }
    public String text() { return text; }
}
