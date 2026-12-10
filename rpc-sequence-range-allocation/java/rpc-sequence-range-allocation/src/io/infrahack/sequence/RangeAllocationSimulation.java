package io.infrahack.sequence;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

public class RangeAllocationSimulation {
    private static final int REQUESTS = 1_200;
    private static final int WORKERS = 8;
    private static final int RPC_DELAY_MILLIS = 100;

    public static void main(String[] args) throws Exception {
        System.out.printf("%d requests, %d workers, %d ms simulated RPC delay%n",
                REQUESTS, WORKERS, RPC_DELAY_MILLIS);
        runScenario(1);
        runScenario(1_000);
    }

    private static void runScenario(int batchSize) throws Exception {
        RemoteCounter counter = new InMemoryRemoteCounter();
        AtomicInteger reservations = new AtomicInteger();
        RemoteCounter slowCounter = (name, count) -> {
            reservations.incrementAndGet();
            simulateRpcDelay();
            return counter.addAndGet(name, count);
        };
        String scenario;
        LongSupplier getNextId;
        if (batchSize == 1) {
            scenario = "direct RPC";
            getNextId = () -> slowCounter.addAndGet("orders", 1);
        } else {
            scenario = "range allocation";
            getNextId = new SequenceSupplier(slowCounter, "orders", batchSize)::getNext;
        }

        long[] latencies = new long[REQUESTS];
        CountDownLatch ready = new CountDownLatch(WORKERS);
        CountDownLatch start = new CountDownLatch(1);
        long elapsedNanos;
        try (ExecutorService workers = Executors.newFixedThreadPool(WORKERS)) {
            List<Future<Void>> tasks = new ArrayList<>();
            long startedAt;
            try {
                for (int worker = 0; worker < WORKERS; worker++) {
                    int firstRequest = worker;
                    tasks.add(workers.submit(() -> {
                        ready.countDown();
                        start.await();
                        for (int request = firstRequest; request < REQUESTS; request += WORKERS) {
                            long before = System.nanoTime();
                            getNextId.getAsLong();
                            latencies[request] = System.nanoTime() - before;
                        }
                        return null;
                    }));
                }
                ready.await();
            } finally {
                startedAt = System.nanoTime();
                start.countDown();
            }

            for (Future<Void> task : tasks) {
                task.get();
            }
            elapsedNanos = System.nanoTime() - startedAt;
        }

        double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
        int expectedReservations = (REQUESTS + batchSize - 1) / batchSize;
        int actualReservations = reservations.get();
        if (actualReservations != expectedReservations) {
            throw new AssertionError("Expected " + expectedReservations
                    + " reservations, got " + actualReservations);
        }

        Arrays.sort(latencies);
        long rpcDelayNanos = TimeUnit.MILLISECONDS.toNanos(RPC_DELAY_MILLIS);
        long slowRequests = Arrays.stream(latencies).filter(nanos -> nanos >= rpcDelayNanos).count();
        System.out.printf(Locale.ROOT,
                "%s, batch=%d, reservations=%d, elapsed=%.3f s, throughput=%.1f IDs/s%n",
                scenario, batchSize, actualReservations, elapsedSeconds, REQUESTS / elapsedSeconds);
        System.out.printf(Locale.ROOT,
                "  latency p50=%.4f ms, p95=%.4f ms, p99=%.4f ms, max=%.4f ms, at least %d ms=%d requests%n",
                percentileMillis(latencies, 50), percentileMillis(latencies, 95),
                percentileMillis(latencies, 99), percentileMillis(latencies, 100),
                RPC_DELAY_MILLIS, slowRequests);
    }

    private static void simulateRpcDelay() {
        try {
            Thread.sleep(RPC_DELAY_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Simulated RPC interrupted", e);
        }
    }

    private static double percentileMillis(long[] sortedLatencies, int percentile) {
        int rank = (int) Math.ceil(percentile / 100.0 * sortedLatencies.length);
        return sortedLatencies[rank - 1] / 1_000_000.0;
    }
}
