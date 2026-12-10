package io.infrahack.sequence;

public interface RemoteCounter {
    long addAndGet(String sequenceName, int count);
}
