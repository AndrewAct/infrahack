package io.infrahack.sequence;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class ConcurrentRefillDemo {
    public static void main(String[] args) throws Exception {
        RemoteCounter counter = new InMemoryRemoteCounter();
        AtomicInteger reservations = new AtomicInteger();
        CountDownLatch refillStarted = new CountDownLatch(1);
        CountDownLatch releaseRefill = new CountDownLatch(1);

        RemoteCounter controlledCounter = (name, count) -> {
            if (reservations.incrementAndGet() == 2) {
                refillStarted.countDown();
                await(releaseRefill);
            }
            return counter.addAndGet(name, count);
        };

        SequenceSupplier supplier = new SequenceSupplier(controlledCounter, "orders", 3);

        for (int i = 0; i < 3; i++) {
            supplier.getNext();
        }

        FutureTask<Long> first = new FutureTask<>(supplier::getNext);
        FutureTask<Long> second = new FutureTask<>(supplier::getNext);

        Thread.ofPlatform().start(first);
        try {
            await(refillStarted);
            Thread secondThread = Thread.ofPlatform().start(second);
            waitUntilBlocked(secondThread);
        } finally {
            releaseRefill.countDown();
        }

        long firstId = first.get(5, TimeUnit.SECONDS);
        long secondId = second.get(5, TimeUnit.SECONDS);
        int total = reservations.get();

        System.out.println("firstId=" + firstId + ", secondId=" + secondId + ", total reservations =" + total);
        if (firstId != 4 || secondId != 5 || total != 2) {
            throw new AssertionError("Expected IDs 4 and 5 from one refill");
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Latch interrupted with error", e);
        }
    }

    private static void waitUntilBlocked(Thread thread) throws InterruptedException {
        long start = System.nanoTime();
        while (thread.getState() != Thread.State.BLOCKED) {
            if (!thread.isAlive() || System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) {
                throw new AssertionError("Thread is still alive");
            }
            Thread.sleep(1);
        }
    }
}
