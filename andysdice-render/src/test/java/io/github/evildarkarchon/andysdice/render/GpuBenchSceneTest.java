package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleConsumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The GPU bench (ADR-0014, ticket #61) on a real {@link DiceRenderer} over {@link PacingTransport}: it times every
 * candidate it is given, then the dearest at every Quality Preset, through {@link DiceRenderer#setOnGpuTime},
 * restores any previously registered GPU-time listener when finished, and drives continuous framing cleanly via
 * {@link DiceRenderer#continuousFrames()}. Only invariants: CI's Mesa times say nothing about any GPU (ADR-0005),
 * and few frames are drawn, as the software rasteriser is slow at 1080p.
 */
@Tag("gl")
class GpuBenchSceneTest {

    private static DiceRenderer renderer;

    @BeforeAll
    static void startRenderer() {
        renderer = DiceRenderer.start(new PacingTransport());
    }

    @AfterAll
    static void stopRenderer() {
        if (renderer != null) {
            renderer.close();
        }
    }

    @AfterEach
    void drainRendererBetweenTests() throws Exception {
        Thread.interrupted();
        renderer.submit(() -> {
            renderer.drainAndRestoreGpuTimeListener(null);
            return null;
        }).get(20, TimeUnit.SECONDS);
    }

    @Test
    void itTimesEveryCandidateThenTheDearestAtEveryPresetAndRestoresPriorGpuTimeListener() throws Exception {
        List<GpuBench.Scene> candidates = List.of(GpuBench.scenes().getFirst(), GpuBench.scenes().getLast());
        List<Double> leakedDuringBench = new CopyOnWriteArrayList<>();
        AtomicBoolean acceptPostBench = new AtomicBoolean();
        CompletableFuture<Double> postBenchTime = new CompletableFuture<>();
        DoubleConsumer priorListener = ms -> {
            if (acceptPostBench.get()) {
                postBenchTime.complete(ms);
            } else {
                leakedDuringBench.add(ms);
            }
        };
        renderer.setOnGpuTime(priorListener);

        GpuBench.Report report;
        try {
            report = GpuBench.run(renderer, candidates, 1, 1, 2, 3);

            assertThat(report.search()).extracting(GpuBench.GpuTime::scene).containsExactlyElementsOf(candidates);
            assertThat(report.search()).allSatisfy(time -> {
                assertThat(time.preset()).isEqualTo(GpuBench.BUDGETED_PRESET);
                assertThat(time.frames()).isEqualTo(2);
                assertThat(time.millis()).isPositive();
            });
            assertThat(report.byPreset()).containsOnlyKeys(QualityPreset.values());
            assertThat(report.byPreset().values()).allSatisfy(time -> {
                assertThat(time.scene()).isEqualTo(report.worst().scene());
                assertThat(time.frames()).isEqualTo(3);
                assertThat(time.millis()).isPositive();
            });
            assertThat(report.byPreset()).allSatisfy((preset, time) -> assertThat(time.preset()).isEqualTo(preset));

            // Let the render loop finish any queued iteration and GPU work before sending any post-bench frame so
            // any leaked bench draw or timer query would fire into priorListener here.
            renderer.submit(() -> null).get(20, TimeUnit.SECONDS);
            renderer.submit(() -> {
                renderer.finishGpuTimes();
                return null;
            }).get(20, TimeUnit.SECONDS);
            assertThat(leakedDuringBench)
                    .as("bench frames must not leak into a previously registered GPU-time listener")
                    .isEmpty();

            // Verify the prior listener was restored and receives GPU times for subsequent frames.
            acceptPostBench.set(true);
            renderer.render(RenderFrame.EMPTY);
            assertThat(postBenchTime.get(20, TimeUnit.SECONDS))
                    .as("restored prior GPU-time listener receives time for a frame drawn after GpuBench.run")
                    .isPositive();
            assertThat(renderer.swapGpuTimeListener(null))
                    .as("the exact prior listener reference was restored")
                    .isSameAs(priorListener);
        } finally {
            renderer.setOnGpuTime(null);
        }
    }

    @Test
    void interruptedBenchStillDrainsPendingFrameAndRestoresPriorListenerWithoutLeak() throws Exception {
        List<GpuBench.Scene> candidates = List.of(GpuBench.scenes().getFirst());
        List<Double> leaked = new CopyOnWriteArrayList<>();
        AtomicBoolean acceptPostBench = new AtomicBoolean();
        CompletableFuture<Double> postBenchTime = new CompletableFuture<>();
        DoubleConsumer priorListener = ms -> {
            if (acceptPostBench.get()) {
                postBenchTime.complete(ms);
            } else {
                leaked.add(ms);
            }
        };
        renderer.setOnGpuTime(priorListener);
        try {
            // Pre-interrupt so measure() exits immediately while resize()/render() have already left frameRequested
            // set on the render thread.
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> GpuBench.run(renderer, candidates, 0, 0, 1, 1))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("interrupted");
            assertThat(Thread.interrupted())
                    .as("interrupt status is preserved across GpuBench.run cleanup")
                    .isTrue();

            // Give the render loop a full cycle and flush GPU queries: no pending bench frame may time into
            // priorListener.
            renderer.submit(() -> null).get(20, TimeUnit.SECONDS);
            renderer.submit(() -> {
                renderer.finishGpuTimes();
                return null;
            }).get(20, TimeUnit.SECONDS);
            assertThat(leaked)
                    .as("pending bench frame must not leak into restored GPU-time listener after interruption")
                    .isEmpty();
            assertThat(renderer.swapGpuTimeListener(priorListener))
                    .as("the exact prior listener reference was restored")
                    .isSameAs(priorListener);

            acceptPostBench.set(true);
            renderer.render(RenderFrame.EMPTY);
            assertThat(postBenchTime.get(20, TimeUnit.SECONDS))
                    .as("restored prior listener still receives timings for frames drawn after the aborted bench")
                    .isPositive();
        } finally {
            Thread.interrupted();
            renderer.setOnGpuTime(null);
        }
    }

    @Test
    void continuousFramesIsReferenceCountedAndIdempotentOnClose() throws Exception {
        renderer.resize(64, 64);
        renderer.render(RenderFrame.EMPTY);
        AtomicInteger seen = new AtomicInteger();
        CompletableFuture<Void> fiveFrames = new CompletableFuture<>();
        renderer.setOnGpuTime(ms -> {
            if (seen.incrementAndGet() >= 5) {
                fiveFrames.complete(null);
            }
        });
        try {
            AutoCloseable first = renderer.continuousFrames();
            AutoCloseable second = renderer.continuousFrames();
            // Closing the first token twice must decrement only once, leaving the second token active.
            first.close();
            first.close();
            try {
                fiveFrames.get(20, TimeUnit.SECONDS);
            } finally {
                second.close();
                second.close();
            }
            assertThat(seen.get()).isGreaterThanOrEqualTo(5);
        } finally {
            renderer.setOnGpuTime(null);
        }
    }
}
