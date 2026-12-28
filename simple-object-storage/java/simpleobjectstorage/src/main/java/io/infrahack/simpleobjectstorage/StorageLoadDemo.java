package io.infrahack.simpleobjectstorage;

import io.infrahack.simpleobjectstorage.model.Principal;
import io.infrahack.simpleobjectstorage.model.Role;
import io.infrahack.simpleobjectstorage.service.ObjectStorageService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class StorageLoadDemo {
    public static void main(String[] args) throws Exception {
        int workers = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int operations = args.length > 1 ? Integer.parseInt(args[1]) : 160_000;
        if (workers < 1 || workers > 64 || operations < workers || operations > 1_000_000) {
            throw new IllegalArgumentException("Use 1–64 workers and workers–1,000,000 operations");
        }
        run(1, 20_000, false);
        run(1, operations, true);
        if (workers > 1) {
            run(workers, 20_000, false);
            run(workers, operations, true);
        }
    }

    private static void run(int workers, int operations, boolean report) throws Exception {
        ObjectStorageService storage = new ObjectStorageService();
        storage.registerUser("owner");
        storage.registerUser("editor");
        storage.registerGroup("team");
        storage.addGroupMember("team", "editor");
        byte[] content = new byte[256];
        UUID target = storage.createObject("owner", "shared", content).id();
        storage.grantAccess("owner", target, Principal.group("team"), Role.EDITOR);
        for (int i = 0; i < 24; i++) {
            UUID id = storage.createObject("owner", "document " + i, content).id();
            storage.grantAccess("owner", id, Principal.group("team"), Role.VIEWER);
        }

        long[] latency = new long[operations];
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        long elapsed;
        try {
            for (int worker = 0; worker < workers; worker++) {
                int from = operations * worker / workers;
                int to = operations * (worker + 1) / workers;
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int operation = from; operation < to; operation++) {
                        long before = System.nanoTime();
                        switch (operation % 8) {
                            case 0 -> storage.appendVersion("editor", target, content);
                            case 1 -> storage.listAccessibleObjects("editor", null, 10);
                            default -> storage.readLatest("editor", target);
                        }
                        latency[operation] = System.nanoTime() - before;
                    }
                    return null;
                }));
            }
            if (!ready.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Workers failed to start");
            }
            long started = System.nanoTime();
            start.countDown();
            for (Future<?> task : tasks) {
                task.get(30, TimeUnit.SECONDS);
            }
            elapsed = System.nanoTime() - started;
        } finally {
            executor.shutdownNow();
        }

        int expectedVersion = 1 + (operations + 7) / 8;
        if (storage.readLatest("owner", target).versionNumber() != expectedVersion) {
            throw new AssertionError("The final version number did not include every append");
        }
        if (report) {
            Arrays.sort(latency);
            System.out.printf(Locale.ROOT,
                    "%d workers, %,d ops, %,.0f ops/s, p50=%.2f µs, p95=%.2f µs, p99=%.2f µs, max=%.2f µs, latest=v%d%n",
                    workers, operations, operations * 1_000_000_000.0 / elapsed,
                    percentile(latency, 50), percentile(latency, 95), percentile(latency, 99),
                    percentile(latency, 100), expectedVersion);
        }
    }

    private static double percentile(long[] sorted, int percentile) {
        int rank = (sorted.length * percentile + 99) / 100;
        return sorted[rank - 1] / 1_000.0;
    }
}
