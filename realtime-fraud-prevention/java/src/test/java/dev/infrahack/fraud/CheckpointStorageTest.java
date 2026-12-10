package dev.infrahack.fraud;

import java.nio.file.Path;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.configuration.CheckpointingOptions;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.runtime.checkpoint.OperatorSubtaskState;
import org.apache.flink.runtime.state.CheckpointStorage;
import org.apache.flink.runtime.state.CheckpointStorageLoader;
import org.apache.flink.runtime.state.hashmap.HashMapStateBackend;
import org.apache.flink.runtime.state.storage.JobManagerCheckpointStorage;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.apache.flink.util.ExceptionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static org.junit.jupiter.api.Assertions.*;

/** Red/green pair on one real Admission fixture: why the runner needs filesystem snapshot storage. */
class CheckpointStorageTest {
    private static final Logger logger = LoggerFactory.getLogger(CheckpointStorageTest.class);
    private static final int MEMORY_STORAGE_LIMIT = 5 * 1024 * 1024;
    private static final int LARGE_EVENTS = 4000;

    @TempDir Path temporary;

    @Test void defaultMemoryCheckpointStorageRejectsAdmissionStateBeyondFiveMiB() {
        // Red: the runner's previous storage. Fails here if Flink changes the default limit or the fixture shrinks.
        var failure = assertThrows(Exception.class, () -> snapshotLargeAdmissionState(new JobManagerCheckpointStorage()));
        assertTrue(ExceptionUtils.findThrowableWithMessage(failure, "maxSize=" + MEMORY_STORAGE_LIMIT).isPresent(),
            () -> "expected the memory-backed size limit, got " + failure);
    }

    @Test void streamingRunnerCheckpointBeyondFiveMiBCanRestoreBusinessDedup() throws Exception {
        // Green: the real entry point's storage, with only its directory replaced for test isolation.
        var config = Configuration.fromMap(KafkaPaymentCepJob.environment().getConfiguration().toMap());
        assertEquals("filesystem", config.get(CheckpointingOptions.CHECKPOINT_STORAGE));
        config.set(CheckpointingOptions.CHECKPOINTS_DIRECTORY, temporary.resolve("streaming-checkpoints").toUri().toString());
        var storage = CheckpointStorageLoader.load(null, new HashMapStateBackend(), config, new Configuration(),
            getClass().getClassLoader(), logger);

        var snapshot = snapshotLargeAdmissionState(storage);
        assertTrue(snapshot.getStateSize() > MEMORY_STORAGE_LIMIT, "exercise the previous memory-checkpoint limit");
        assertRestoredStateRejectsDuplicate(storage, snapshot);
    }

    private static OperatorSubtaskState snapshotLargeAdmissionState(CheckpointStorage storage) throws Exception {
        try (var h = admissionHarness()) {
            h.setCheckpointStorage(storage); h.open();
            for (int i = 0; i < LARGE_EVENTS; i++) {
                Payment payment = largePayment(i);
                h.processElement(new StreamRecord<>(payment, payment.occurredAt));
            }
            return h.snapshot(1, 1);
        }
    }

    private static void assertRestoredStateRejectsDuplicate(CheckpointStorage storage, OperatorSubtaskState snapshot)
            throws Exception {
        Payment first = largePayment(0);
        try (var h = admissionHarness()) {
            h.setCheckpointStorage(storage); h.setup(); h.initializeState(snapshot); h.open();
            h.processElement(new StreamRecord<>(first, first.occurredAt));
            assertTrue(h.extractOutputValues().isEmpty());
            assertEquals(1, h.getSideOutput(Admission.REJECTED).size());
            assertEquals("duplicate:large_0", h.getSideOutput(Admission.REJECTED).peek().getValue());
        }
    }

    private static KeyedOneInputStreamOperatorTestHarness<String, Payment, Payment> admissionHarness() throws Exception {
        return new KeyedOneInputStreamOperatorTestHarness<>(new KeyedProcessOperator<>(new Admission()), Payment::key, Types.STRING);
    }

    private static Payment largePayment(int i) throws Exception {
        return PaymentJson.parse(Timelines.event("large_" + i, "large", i, i, false));
    }
}
