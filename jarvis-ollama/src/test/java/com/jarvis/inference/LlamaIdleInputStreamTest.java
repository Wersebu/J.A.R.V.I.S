package com.jarvis.inference;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class LlamaIdleInputStreamTest {
    private static final Duration IDLE = Duration.ofSeconds(2);
    private final List<Runnable> alarms = new ArrayList<>();
    private final ScheduledExecutorService timer = mock(ScheduledExecutorService.class);

    private LlamaIdleInputStream watch(InputStream source) {
        doAnswer(call -> {
            alarms.add(call.getArgument(0));
            return mock(ScheduledFuture.class);
        }).when(timer).schedule(any(Runnable.class), eq(IDLE.toNanos()), eq(TimeUnit.NANOSECONDS));
        return new LlamaIdleInputStream(source, IDLE, timer);
    }

    @Test
    void progressRetiresOldDeadlinesEvenIfTheirCallbacksWereAlreadyQueued() throws Exception {
        var closed = new AtomicInteger();
        var reads = new AtomicInteger();
        var body = watch(new InputStream() {
            @Override
            public int read() {
                int read = reads.incrementAndGet();
                // Simulate each old alarm reaching the executor after several bounded reads.
                if (read > 1) alarms.get(read - 2).run();
                return read < 5 ? read : -1;
            }

            @Override
            public void close() {
                closed.incrementAndGet();
            }
        });
        for (int i = 1; i < 5; i++) assertThat(body.read()).isEqualTo(i);
        assertThat(body.read()).isEqualTo(-1);
        assertThat(alarms).hasSize(5);
        assertThat(closed).hasValue(0);
    }

    @Test
    void anActuallyStalledReadClosesTheBodyAndSurfacesATypedTimeout() {
        var closed = new CountDownLatch(1);
        var body = watch(new InputStream() {
            @Override
            public int read() throws IOException {
                alarms.getFirst().run();
                try {
                    if (!closed.await(2, TimeUnit.SECONDS)) throw new AssertionError("watchdog never closed the body");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                throw new IOException("closed");
            }

            @Override
            public void close() {
                closed.countDown();
            }
        });
        assertThatThrownBy(body::read).isInstanceOf(LlamaIdleInputStream.IdleTimeoutException.class)
                .hasCauseInstanceOf(IOException.class);
        assertThat(alarms).hasSize(1);
    }
}
