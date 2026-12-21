package io.typstjava;

final class NativeBridge {
    static {
        NativeLoader.load();
        NativeLoader.checkAbi(abiVersion());
    }
    static final byte[][] EMPTY = new byte[0][];
    private static native int abiVersion();
    static native long create(byte[][] fonts, byte[][] aliases, int cacheBytes, byte[][] defaults,
                              byte[][] packages, byte[][] paths, byte[][] contents);
    static native void destroy(long id);
    static native byte[][] layout(long id, byte[] entry, byte[][] packages, byte[][] paths,
                                  byte[][] contents, byte[] inputs, boolean project);
    static native byte[][] check(long id, byte[] name, byte[] source);
    static native byte[][] dependencies(long id);
    static native byte[] coverage(long id, byte[] family);
    static native byte[][] export(long document, int format, int first, int last, int dpi, byte[][] options);
    static native byte[][] query(long document, byte[] selector);
    static native byte[][] fonts(long id);
    static native byte[] cache(long id, boolean clear);
    static native byte[][] unpack(byte[] archive);
}
