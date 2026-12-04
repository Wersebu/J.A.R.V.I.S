package com.jarvis.inference;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounds each blocking transport read, not the lifetime of a progressing SSE response. */
final class LlamaIdleInputStream extends FilterInputStream {
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "llama-body-idle-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        TIMER.setRemoveOnCancelPolicy(true);
    }

    private final long idleNanos;
    private final ScheduledExecutorService timer;

    LlamaIdleInputStream(InputStream input, Duration timeout) {
        this(input, timeout, TIMER);
    }

    LlamaIdleInputStream(InputStream input, Duration timeout, ScheduledExecutorService timer) {
        super(input);
        idleNanos = timeout.toNanos();
        this.timer = timer;
    }

    @Override public int read() throws IOException {
        return readWithTimeout(in::read);
    }

    @Override public int read(byte[] bytes, int offset, int length) throws IOException {
        return readWithTimeout(() -> in.read(bytes, offset, length));
    }

    private int readWithTimeout(Read operation) throws IOException {
        var pending = new AtomicBoolean(true);
        var alarm = timer.schedule(() -> {
            if (pending.compareAndSet(true, false)) {
                Thread.startVirtualThread(() -> {
                    try { in.close(); } catch (IOException ignored) { }
                });
            }
        }, idleNanos, TimeUnit.NANOSECONDS);

        try {
            int result;
            try {
                result = operation.read();
            } catch (IOException transportFailure) {
                if (pending.compareAndSet(true, false)) throw transportFailure;
                var failure = new IdleTimeoutException();
                failure.initCause(transportFailure);
                throw failure;
            }
            if (!pending.compareAndSet(true, false)) throw new IdleTimeoutException();
            return result;
        } finally {
            pending.set(false);
            alarm.cancel(false);
        }
    }

    static final class IdleTimeoutException extends SocketTimeoutException {
        IdleTimeoutException() {
            super("Timed out waiting for bytes from llama-server");
        }
    }

    @FunctionalInterface
    private interface Read {
        int read() throws IOException;
    }
}
