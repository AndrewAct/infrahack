package io.infrahack.sequence;

import java.util.HashMap;
import java.util.Map;

public class SequenceSupplier {
    private final RemoteCounter counter;
    private final String sequenceName;
    private final int batchSize;

    private long lastIssued;
    private long upper;

    public SequenceSupplier(RemoteCounter counter, String sequenceName, int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be greater than 0");
        }
        this.counter = counter;
        this.sequenceName = sequenceName;
        this.batchSize = batchSize;
    }

    public synchronized long getNext() {
        if (lastIssued == upper) {
            long newUpper = counter.addAndGet(sequenceName, batchSize);
            lastIssued = newUpper - batchSize;
            upper = newUpper;
        }
        return ++lastIssued;
    }

}
