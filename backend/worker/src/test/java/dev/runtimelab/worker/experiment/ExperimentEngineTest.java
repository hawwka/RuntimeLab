package dev.runtimelab.worker.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.ExperimentConfig;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerEvent.Ack;
import dev.runtimelab.protocol.WorkerEvent.AckReason;
import dev.runtimelab.protocol.WorkerEvent.AckStatus;
import dev.runtimelab.protocol.WorkerEvent.Notice;
import dev.runtimelab.protocol.WorkerEvent.NoticeCode;
import dev.runtimelab.protocol.WorkerState;
import dev.runtimelab.protocol.WorkerState.RunStatus;
import dev.runtimelab.protocol.WorkerState.StopReason;

class ExperimentEngineTest {
    @Test
    void pacerKeepsFractionalCreditAndDropsExcessCatchUpAfterAStall() {
        var pacer = new AllocationPacer(new ExperimentConfig(1024, 1, 30, false));
        assertThat(pacer.take(500_000, 10_000)).isZero();
        assertThat(pacer.take(1_000_000, 10_000)).isEqualTo(1);
        assertThat(pacer.take(1_500_000, 10_000)).isZero();
        assertThat(pacer.take(2_000_000, 10_000)).isEqualTo(1);
        assertThat(pacer.take(20_000_000_000L, 10_000)).isEqualTo(1024);
        assertThat(pacer.take(20_000_000_001L, 10_000)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"65535,RETENTION_BYTE_LIMIT,1024", "256,RETENTION_OBJECT_LIMIT,65536",
            "1024,RETENTION_BYTE_LIMIT,65536"})
    void stopsAtEitherCapWithoutOvershooting(int payloadBytes, StopReason reason, int objects) throws Exception {
        try (var fixture = new Fixture(Duration.ofMinutes(1))) {
            UUID runId = UUID.randomUUID();
            fixture.accept(new Command.Start(runId, new ExperimentConfig(payloadBytes, 16, 30, true)));
            while (fixture.engine.snapshot().runStatus() == RunStatus.RUNNING) {
                fixture.advanceBatch();
            }
            WorkerState finished = fixture.engine.snapshot();
            assertThat(finished.stopReason()).isEqualTo(reason);
            assertThat(finished.retainedObjectCount()).isEqualTo(objects);
            assertThat(finished.retainedPayloadBytes()).isEqualTo((long) objects * payloadBytes);
            assertThat(finished.allocatedPayloadBytesThisRun()).isEqualTo(finished.retainedPayloadBytes());
            assertThat(finished.retentionExpiresAt()).isEqualTo(Instant.EPOCH.plusSeconds(60));
        }
    }

    @Test
    void rejectsOverlapsRetainsAfterStopAndClearsBeforeNextRun() throws Exception {
        try (var fixture = new Fixture(Duration.ofMinutes(1))) {
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            var config = new ExperimentConfig(1024, 4, 15, true);
            fixture.accept(new Command.Start(first, config));
            fixture.advanceBatch();
            fixture.reject(new Command.Start(second, config), AckReason.INVALID_STATE);
            fixture.reject(new Command.Stop(second), AckReason.STALE_RUN_ID);
            fixture.reject(new Command.Release(), AckReason.INVALID_STATE);
            fixture.reject(new Command.RequestGc(), AckReason.INVALID_STATE);
            fixture.accept(new Command.Stop(first));
            WorkerState stopped = fixture.engine.snapshot();
            assertThat(stopped.runStatus()).isEqualTo(RunStatus.STOPPED);
            assertThat(stopped.retainedPayloadBytes()).isPositive().isEqualTo(stopped.allocatedPayloadBytesThisRun());
            fixture.time.addAndGet(Duration.ofSeconds(20).toNanos());
            fixture.reject(new Command.Start(second, config), AckReason.RETENTION_NOT_CLEARED);
            assertThat(fixture.engine.snapshot()).isEqualTo(stopped);
            fixture.accept(new Command.Release());
            WorkerState released = fixture.engine.snapshot();
            assertThat(released.retainedPayloadBytes()).isZero();
            assertThat(released.retainedObjectCount()).isZero();
            assertThat(released.retentionExpiresAt()).isNull();
            assertThat(released.allocatedPayloadBytesThisRun()).isEqualTo(stopped.allocatedPayloadBytesThisRun());
            assertThat(fixture.gcCalls.get()).isZero();
            fixture.reject(new Command.Start(first, config), AckReason.STALE_RUN_ID);
            fixture.accept(new Command.Start(second, new ExperimentConfig(1024, 4, 1, false)));
            fixture.reject(new Command.Stop(first), AckReason.STALE_RUN_ID);
            fixture.advanceBatch();
            fixture.time.addAndGet(Duration.ofSeconds(1).toNanos());
            await(() -> fixture.engine.snapshot().runStatus() == RunStatus.COMPLETED);
            assertThat(fixture.engine.snapshot().stopReason()).isEqualTo(StopReason.DURATION_ELAPSED);
            assertThat(fixture.engine.snapshot().retainedPayloadBytes()).isZero();
        }
    }

    @Test
    void expiryReleasesReferencesAndEmitsNoticeWithoutRequestingGc() throws Exception {
        try (var fixture = new Fixture(Duration.ofMillis(300))) {
            UUID runId = UUID.randomUUID();
            fixture.accept(new Command.Start(runId, new ExperimentConfig(1024, 4, 1, true)));
            fixture.advanceBatch();
            fixture.time.addAndGet(Duration.ofSeconds(1).toNanos());
            fixture.event(event -> event instanceof WorkerState state && state.runStatus() == RunStatus.COMPLETED);
            var notice = (Notice) fixture.event(
                    event -> event instanceof Notice item && item.code() == NoticeCode.RETENTION_AUTO_CLEARED);
            assertThat(notice.runId()).isEqualTo(runId);
            assertThat(fixture.engine.snapshot().retainedObjectCount()).isZero();
            assertThat(fixture.engine.snapshot().retentionExpiresAt()).isNull();
            assertThat(fixture.gcCalls.get()).isZero();
            fixture.accept(new Command.Start(UUID.randomUUID(), new ExperimentConfig(1024, 4, 1, false)));
        }
    }

    @Test
    void gcCooldownUsesMonotonicTimeAndOnlyAcceptedRequestsInvokeGc() throws Exception {
        try (var fixture = new Fixture(Duration.ofMinutes(1))) {
            fixture.accept(new Command.RequestGc());
            await(() -> fixture.gcCalls.get() == 1);
            fixture.time.set(Duration.ofSeconds(5).toNanos() - 1);
            fixture.reject(new Command.RequestGc(), AckReason.GC_THROTTLED);
            assertThat(fixture.gcCalls.get()).isEqualTo(1);
            fixture.time.incrementAndGet();
            await(() -> {
                try {
                    return fixture.command(new Command.RequestGc()).status() == AckStatus.ACCEPTED;
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
            await(() -> fixture.gcCalls.get() == 2);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("condition within five seconds").isNegative();
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicLong time = new AtomicLong();
        final AtomicInteger gcCalls = new AtomicInteger();
        final AtomicReference<Throwable> failed = new AtomicReference<>();
        final ArrayBlockingQueue<WorkerEvent> events = new ArrayBlockingQueue<>(64);
        final ExperimentEngine engine;

        Fixture(Duration ttl) {
            engine = new ExperimentEngine(events::add, failed::set, time::get,
                    Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), gcCalls::incrementAndGet, ttl);
        }

        void advanceBatch() {
            long before = engine.snapshot().allocatedPayloadBytesThisRun();
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(100));
            await(() -> engine.snapshot().allocatedPayloadBytesThisRun() > before);
        }

        void accept(Command command) throws Exception {
            assertThat(command(command).status()).isEqualTo(AckStatus.ACCEPTED);
        }

        void reject(Command command, AckReason reason) throws Exception {
            assertThat(command(command).reason()).isEqualTo(reason);
        }

        Ack command(Command command) throws Exception {
            UUID id = UUID.randomUUID();
            engine.handle(id, command);
            return (Ack) event(item -> item instanceof Ack ack && ack.commandId().equals(id));
        }

        WorkerEvent event(Predicate<WorkerEvent> matches) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (true) {
                WorkerEvent event = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                assertThat(event).as("experiment event").isNotNull();
                if (matches.test(event)) {
                    return event;
                }
            }
        }

        @Override
        public void close() throws Exception {
            engine.close();
            assertThat(failed.get()).isNull();
        }
    }
}
