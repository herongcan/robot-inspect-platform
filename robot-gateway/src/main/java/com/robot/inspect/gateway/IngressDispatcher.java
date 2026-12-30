package com.robot.inspect.gateway;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dispatches MQTT ingress work across device-sharded, bounded queues with synchronous batch confirmation.
 *
 * <p>One device always maps to the same single-threaded worker so per-device sequence,
 * credential generation and receipt semantics stay serial. Distinct shards run in parallel.
 * A bounded collector drains incoming requests into batches, submits them across shards, and only
 * completes each request's future after its work finishes. The caller awaits that future before
 * acknowledging QoS 1 delivery, so a failed publication keeps its MQTT receipt and EMQX redelivers.
 * A full queue applies backpressure to the callback thread instead of dropping work or growing
 * without bound.
 */
final class IngressDispatcher implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(IngressDispatcher.class);
    private static final long OFFER_TIMEOUT_MS = 5000;

    private record Request(String deviceId, Runnable task, CompletableFuture<Void> result) {}

    private final List<BlockingQueue<Runnable>> queues = new ArrayList<>();
    private final List<ExecutorService> workers = new ArrayList<>();
    private final BlockingQueue<Request> incoming;
    private final Thread batcher;
    private final int batchSize;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final MeterRegistry metrics;

    IngressDispatcher(int shards, int queueCapacity, MeterRegistry metrics) {
        this(shards, queueCapacity, shards, metrics);
    }

    IngressDispatcher(int shards, int queueCapacity, int batchSize, MeterRegistry metrics) {
        if (shards < 1 || queueCapacity < 1 || batchSize < 1) {
            throw new IllegalArgumentException("Ingress shards, queue capacity and batch size must be positive");
        }
        this.metrics = metrics;
        this.batchSize = batchSize;
        this.incoming = new ArrayBlockingQueue<>(Math.max(1, shards * queueCapacity));
        for (int index = 0; index < shards; index++) {
            BlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(queueCapacity);
            queues.add(queue);
            ExecutorService worker = Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("mqtt-ingress-" + index + "-", 0).factory());
            workers.add(worker);
            worker.execute(() -> consume(queue));
        }
        this.batcher = Thread.ofPlatform().daemon().name("mqtt-ingress-batcher").factory()
                .newThread(this::collect);
        this.batcher.start();
        Gauge.builder("robot.ingress.queue.depth", this, IngressDispatcher::queued)
                .strongReference(true).register(metrics);
        Gauge.builder("robot.ingress.active", inFlight, AtomicInteger::get)
                .strongReference(true).register(metrics);
    }

    private void consume(BlockingQueue<Runnable> queue) {
        while (!closed.get() || !queue.isEmpty()) {
            try {
                Runnable task = queue.poll(100, TimeUnit.MILLISECONDS);
                if (task == null) {
                    continue;
                }
                inFlight.incrementAndGet();
                try {
                    task.run();
                } finally {
                    inFlight.decrementAndGet();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException | Error failure) {
                LOG.error("MQTT ingress worker failed error={}", failure.getClass().getSimpleName());
            }
        }
    }

    private void collect() {
        while (!closed.get() || !incoming.isEmpty()) {
            try {
                Request first = incoming.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                List<Request> batch = new ArrayList<>(batchSize);
                batch.add(first);
                incoming.drainTo(batch, batchSize - 1);
                dispatch(batch);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void dispatch(List<Request> batch) {
        for (Request request : batch) {
            dispatchToShard(request).whenComplete((ignored, failure) -> {
                if (failure == null) {
                    request.result.complete(null);
                } else {
                    request.result.completeExceptionally(
                            failure instanceof CompletionException ? failure.getCause() : failure);
                }
            });
        }
    }

    private CompletableFuture<Void> dispatchToShard(Request request) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        BlockingQueue<Runnable> queue = queues.get(Math.floorMod(request.deviceId().hashCode(), queues.size()));
            Runnable wrapped = () -> {
                try {
                    request.task().run();
                    result.complete(null);
                } catch (RuntimeException | Error failure) {
                    result.completeExceptionally(failure);
                }
            };
        try {
            if (!queue.offer(wrapped, OFFER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                metrics.counter("robot.ingress.rejected").increment();
                result.completeExceptionally(new IllegalStateException("Ingress shard saturated"));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            metrics.counter("robot.ingress.rejected").increment();
            result.completeExceptionally(new IllegalStateException("Gateway ingress interrupted", interrupted));
        }
        return result;
    }

    CompletableFuture<Void> submit(String deviceId, Runnable task) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        if (closed.get()) {
            metrics.counter("robot.ingress.rejected").increment();
            result.completeExceptionally(new IllegalStateException("Gateway ingress is stopping"));
            return result;
        }
        try {
            if (!incoming.offer(new Request(deviceId, task, result), OFFER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                metrics.counter("robot.ingress.rejected").increment();
                result.completeExceptionally(new IllegalStateException("Ingress collector saturated"));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            metrics.counter("robot.ingress.rejected").increment();
            result.completeExceptionally(new IllegalStateException("Gateway ingress interrupted", interrupted));
        }
        return result;
    }

    private double queued() {
        long total = incoming.size();
        for (BlockingQueue<Runnable> queue : queues) {
            total += queue.size();
        }
        return total;
    }

    void awaitIdle(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (inFlight.get() == 0 && queued() == 0) {
                return;
            }
            Thread.sleep(5);
        }
        throw new IllegalStateException("Ingress work did not drain within " + timeoutMillis + " ms");
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            batcher.join(10_000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        for (ExecutorService worker : workers) {
            worker.shutdown();
        }
        for (ExecutorService worker : workers) {
            try {
                if (!worker.awaitTermination(10, TimeUnit.SECONDS)) {
                    worker.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                worker.shutdownNow();
                return;
            }
        }
    }
}
