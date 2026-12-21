package io.typstjava;

import java.io.*;
import java.util.*;

/** Noto Sans CJK SC Regular from the Noto CJK project. */
public final class NotoScProvider implements FontProvider {
    @Override public InputStream open() throws IOException {
        InputStream stream = NotoScProvider.class.getResourceAsStream("/NotoSansCJKsc-Regular.otf");
        if (stream == null) throw new FileNotFoundException("NotoSansCJKsc-Regular.otf");
        return stream;
    }
    @Override public Map<String, String> aliases() {
        return Collections.singletonMap("思源黑体", "Noto Sans CJK SC");
    }
}
