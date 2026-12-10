package io.infrahack.sequence;

public class Main {
    public static void main() {
        RemoteCounter counter = new InMemoryRemoteCounter();
        RemoteCounter loggingCounter = (name, count) -> {
            long upper = counter.addAndGet(name, count);
            System.out.println("reserved up to: " + upper);
            return upper;
        };
        SequenceSupplier supplier = new SequenceSupplier(loggingCounter, "orders", 3);
        for (int i = 0; i < 4; i++) {
            System.out.println("issued " + supplier.getNext());
        }
    }
}
