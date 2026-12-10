package io.infrahack.sequence;

import java.util.HashMap;
import java.util.Map;

public final class InMemoryRemoteCounter implements RemoteCounter {
    private final Map<String, Long> counter = new HashMap<>();

    @Override
    public synchronized long addAndGet(String sequenceName, int count) {
        if (count <= 0) {
            throw new IllegalArgumentException();
        }
        long current = counter.getOrDefault(sequenceName, 0L);
        long upper = Math.addExact(current, count);
        counter.put(sequenceName, upper);
        return upper;
    }
}
