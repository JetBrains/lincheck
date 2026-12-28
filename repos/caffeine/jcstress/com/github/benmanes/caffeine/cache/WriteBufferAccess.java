package com.github.benmanes.caffeine.cache;

import java.util.Queue;

/**
 * Gives the jcstress test (package hunt) access to the package-private write-buffer queue.
 * Only constructs the library's class; the queue code under test is the library's.
 */
public final class WriteBufferAccess {
    private WriteBufferAccess() {}

    public static <E> Queue<E> newQueue(int initialCapacity, int maxCapacity) {
        return new MpscGrowableArrayQueue<>(initialCapacity, maxCapacity);
    }
}
