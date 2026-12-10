package io.infrahack.sequence;

import java.util.concurrent.atomic.AtomicInteger;

public class RefillFailureDemo {
    public static void main(String[] args) {
        verifyRecovery(false, 4);
        verifyRecovery(true, 7);
    }

    private static void verifyRecovery(boolean commitBeforeFailure, long expectedFirstId) {
        RemoteCounter counter = new InMemoryRemoteCounter();
        AtomicInteger attempts = new AtomicInteger();
        IllegalStateException injectedFailure = new IllegalStateException("Simulated refill failure");

        RemoteCounter failingCounter = (name, count) -> {
            if (attempts.incrementAndGet() == 2) {
                if (commitBeforeFailure) {
                    counter.addAndGet(name, count);
                }
                throw injectedFailure;
            }
            return counter.addAndGet(name, count);
        };

        SequenceSupplier supplier = new SequenceSupplier(failingCounter, "orders", 3);
        for (long id = 1; id <= 3; id++) {
            expectEqual(id, supplier.getNext(), "ID from first range");
        }
        expectEqual(1, attempts.get(), "Attempts after draining the first range");

        try {
            supplier.getNext();
            throw new AssertionError("Expected the refill failure to reach the caller");
        } catch (IllegalStateException failure) {
            if (failure != injectedFailure) {
                throw new AssertionError("Expected the injected failure", failure);
            }
        }
        expectEqual(2, attempts.get(), "Attempts after the failure");

        long firstId = supplier.getNext();
        expectEqual(expectedFirstId, firstId, "First ID after recovery");
        expectEqual(3, attempts.get(), "Attempts after recovery");

        long secondId = supplier.getNext();
        expectEqual(expectedFirstId + 1, secondId, "Second ID after recovery");
        expectEqual(3, attempts.get(), "Attempts after a local claim");

        String scenario = commitBeforeFailure ? "Response lost after commit" : "Failed before commit";
        System.out.printf("%s: recovered IDs %d, %d, reservation attempts=%d%n",
                scenario, firstId, secondId, attempts.get());
    }

    private static void expectEqual(long expected, long actual, String description) {
        if (actual != expected) {
            throw new AssertionError(description + ": expected " + expected + ", got " + actual);
        }
    }
}
