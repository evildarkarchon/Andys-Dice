package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleConsumer;
import org.junit.jupiter.api.AfterAll;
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
