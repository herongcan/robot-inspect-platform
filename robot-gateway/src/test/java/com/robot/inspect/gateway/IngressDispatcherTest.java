package com.robot.inspect.gateway;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IngressDispatcherTest {
    @Test
    void sameDeviceTasksRunSeriallyAndInOrder() throws Exception {
        try (var dispatcher = new IngressDispatcher(4, 8, new SimpleMeterRegistry())) {
            var active = new AtomicInteger();
            var order = Collections.synchronizedList(new ArrayList<Integer>());
            var done = new CountDownLatch(60);
            for (int i = 0; i < 60; i++) {
                int sequence = i;
                dispatcher.submit("rb-device-a", () -> {
                    assertEquals(1, active.incrementAndGet(), "Same device executed concurrently");
                    order.add(sequence);
                    active.decrementAndGet();
                    done.countDown();
                });
            }
            assertTrue(done.await(10, TimeUnit.SECONDS));
            dispatcher.awaitIdle(10_000);
            assertEquals(60, order.size());
            for (int i = 0; i < 60; i++) {
                assertEquals(i, order.get(i));
            }
        }
    }

    @Test
    void differentDevicesRunConcurrently() throws Exception {
        try (var dispatcher = new IngressDispatcher(4, 8, new SimpleMeterRegistry())) {
            String first = null, second = null;
            for (int i = 0; i < 100 && second == null; i++) {
                String candidate = "rb-device-" + i;
                if (first == null) {
                    first = candidate;
                } else if (Math.floorMod(first.hashCode(), 4) != Math.floorMod(candidate.hashCode(), 4)) {
                    second = candidate;
                }
            }
            assertNotNull(second, "Could not find two devices in different shards");
            var barrier = new CyclicBarrier(2);
            var done = new CountDownLatch(2);
            dispatcher.submit(first, () -> await(barrier, done));
            dispatcher.submit(second, () -> await(barrier, done));
            assertTrue(done.await(3, TimeUnit.SECONDS), "Different devices were serialized");
        }
    }

    @Test
    void boundedQueueAppliesBackpressureWithoutDropping() throws Exception {
        try (var dispatcher = new IngressDispatcher(1, 1, new SimpleMeterRegistry())) {
            var release = new CountDownLatch(1);
            var accepted = new CountDownLatch(1);
            dispatcher.submit("rb-device-a", () -> {
                accepted.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(accepted.await(3, TimeUnit.SECONDS));
            var completed = new AtomicInteger();
            var submitter = new Thread(() -> {
                for (int i = 0; i < 12; i++) {
                    try {
                        dispatcher.submit("rb-device-a", completed::incrementAndGet)
                                .get(10, TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        return;
                    }
                }
            });
            submitter.start();
            submitter.join(1000);
            assertTrue(submitter.isAlive(), "Unbounded queue accepted all tasks without backpressure");
            release.countDown();
            submitter.join(10_000);
            assertFalse(submitter.isAlive());
            dispatcher.awaitIdle(10_000);
            assertEquals(12, completed.get());
        }
    }

    @Test
    void closingRejectsNewTasksAndDrainsAcceptedWork() throws Exception {
        var dispatcher = new IngressDispatcher(2, 4, new SimpleMeterRegistry());
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new AtomicInteger();
        dispatcher.submit("rb-device-a", () -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            completed.incrementAndGet();
        });
        assertTrue(started.await(3, TimeUnit.SECONDS));
        var accepted = dispatcher.submit("rb-device-a", completed::incrementAndGet);
        dispatcher.close();
        assertThrows(ExecutionException.class, () -> dispatcher.submit("rb-device-b", () -> {}).get(1, TimeUnit.SECONDS));
        release.countDown();
        accepted.get(10, TimeUnit.SECONDS);
        dispatcher.awaitIdle(10_000);
        assertEquals(2, completed.get());
    }

    @Test
    void submissionWaitsForCompletionAndPropagatesFailure() throws Exception {
        try (var dispatcher = new IngressDispatcher(4, 8, 4, new SimpleMeterRegistry())) {
            var release = new CountDownLatch(1);
            var started = new CountDownLatch(1);
            var pending = dispatcher.submit("rb-device-a", () -> {
                started.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertFalse(pending.isDone(), "Future completed before the delivery finished");
            release.countDown();
            pending.get(10, TimeUnit.SECONDS);
            assertTrue(pending.isDone());

            var failed = dispatcher.submit("rb-device-a", () -> {
                throw new IllegalStateException("Unconfirmed publication");
            });
            var thrown = assertThrows(ExecutionException.class, () -> failed.get(10, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
        }
    }

    @Test
    void batchDispatchesAcrossShardsInParallelBeforeCompletion() throws Exception {
        try (var dispatcher = new IngressDispatcher(4, 8, 2, new SimpleMeterRegistry())) {
            String first = null, second = null;
            for (int i = 0; i < 100 && second == null; i++) {
                String candidate = "rb-device-" + i;
                if (first == null) {
                    first = candidate;
                } else if (Math.floorMod(first.hashCode(), 4) != Math.floorMod(candidate.hashCode(), 4)) {
                    second = candidate;
                }
            }
            assertNotNull(second, "Could not find two devices in different shards");
            var barrier = new CyclicBarrier(2);
            var one = dispatcher.submit(first, () -> await(barrier, new CountDownLatch(0)));
            var two = dispatcher.submit(second, () -> await(barrier, new CountDownLatch(0)));
            assertDoesNotThrow(() -> {
                one.get(3, TimeUnit.SECONDS);
                two.get(3, TimeUnit.SECONDS);
            }, "Batch serialized different shards");
        }
    }

    private static void await(CyclicBarrier barrier, CountDownLatch done) {
        try {
            barrier.await(3, TimeUnit.SECONDS);
            done.countDown();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
