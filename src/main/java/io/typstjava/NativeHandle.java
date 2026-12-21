package io.typstjava;

import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Java 8 fallback for abandoned engines and documents. Explicit close releases the handle immediately. */
final class NativeHandle extends PhantomReference<Object> {
    private static final ReferenceQueue<Object> QUEUE = new ReferenceQueue<>();
    private static final Set<NativeHandle> LIVE = ConcurrentHashMap.newKeySet();
    private final AtomicLong id;

    static {
        Thread reaper = new Thread(() -> {
            while (true) {
                try {
                    ((NativeHandle) QUEUE.remove()).release();
                } catch (InterruptedException ignored) {
                    // This daemon has no caller waiting on cancellation.
                }
            }
        }, "typst-java-cleaner");
        reaper.setDaemon(true);
        reaper.setContextClassLoader(null);
        reaper.start();
    }

    NativeHandle(Object owner, long value) {
        super(owner, QUEUE);
        id = new AtomicLong(value);
        LIVE.add(this);
    }

    long getId(String type) {
        long value = id.get();
        if (value == 0) throw new IllegalStateException(type + " closed");
        return value;
    }

    void release() {
        long value = id.getAndSet(0);
        if (value != 0) {
            LIVE.remove(this);
            clear();
            NativeBridge.destroy(value);
        }
    }
}
