package io.typstjava;

import java.io.*;
import java.util.*;

/** ServiceLoader extension for a font file or collection. */
public interface FontProvider {
    InputStream open() throws IOException;
    default Map<String, String> aliases() { return Collections.emptyMap(); }
}
