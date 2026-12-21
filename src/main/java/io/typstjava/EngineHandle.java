package io.typstjava;

import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Java 8 fallback for abandoned engines. Explicit close releases the handle immediately. */
final class EngineHandle extends PhantomReference<TypstEngine> {
    private static final ReferenceQueue<TypstEngine> QUEUE = new ReferenceQueue<>();
    private static final Set<EngineHandle> LIVE = ConcurrentHashMap.newKeySet();
    private final AtomicLong id;

    static {
        Thread reaper = new Thread(() -> {
            while (true) {
                try {
                    ((EngineHandle) QUEUE.remove()).release();
                } catch (InterruptedException ignored) {
                    // This daemon has no caller waiting on cancellation.
                }
            }
        }, "typst-java-cleaner");
        reaper.setDaemon(true);
        reaper.setContextClassLoader(null);
        reaper.start();
    }

    EngineHandle(TypstEngine owner, byte[][] fonts) {
        super(owner, QUEUE);
        id = new AtomicLong(NativeBridge.create(fonts));
        LIVE.add(this);
    }

    long getId() {
        long value = id.get();
        if (value == 0) throw new IllegalStateException("Engine closed");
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
