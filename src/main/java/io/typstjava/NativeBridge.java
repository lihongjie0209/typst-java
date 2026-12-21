package io.typstjava;

final class NativeBridge {
    static {
        NativeLoader.load();
        NativeLoader.checkAbi(abiVersion());
    }
    private static native int abiVersion();
    static native long create(byte[][] fonts);
    static native void destroy(long id);
    static native byte[][] compile(long id, int format, byte[] entry,
                                   byte[][] packages, byte[][] paths, byte[][] contents);
}
