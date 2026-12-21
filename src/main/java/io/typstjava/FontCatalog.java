package io.typstjava;

import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Font family names available to the engine, including aliases. */
public final class FontCatalog {
    private final List<String> names;
    FontCatalog(byte[][] families) {
        List<String> values = new ArrayList<>();
        for (byte[] name : families) values.add(new String(name, UTF_8));
        names = Collections.unmodifiableList(values);
    }

    public List<String> list() { return names; }
    public boolean contains(String name) {
        return names.stream().anyMatch(name::equalsIgnoreCase);
    }
}
