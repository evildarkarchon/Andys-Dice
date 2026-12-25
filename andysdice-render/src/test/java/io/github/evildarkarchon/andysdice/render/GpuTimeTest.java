package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link DiceRenderer}'s GPU timer (ADR-0014): GL timer queries measure how long the GPU spends drawing each frame,
 * and the times are reported off the render thread's own loop, never by stalling it. The slow-GPU Notice and
 * {@code --bench} (ticket #61) read them. Only invariants: CI's Mesa times say nothing about any GPU (ADR-0005).
 */
@Tag("gl")
class GpuTimeTest {

    private static final int SIZE = 96;
    private static final RenderFrame FRAME = RenderFrame.EMPTY
            .withTray(BuiltInTrays.defaultTray())
            .withDice(List.of(new Die(DieKind.D20, new Vector3d(0, 11, 0), new Quaterniond())));

    private static CaptureTransport capture;
    private static DiceRenderer renderer;

    @BeforeAll
    static void startRenderer() throws Exception {
        capture = new CaptureTransport();
        renderer = DiceRenderer.start(capture, FRAME);
        // Size and warm up before any test listens, so each test counts its own frames only.
        capture.take(renderer, FRAME, SIZE, SIZE).get(20, TimeUnit.SECONDS);
    }

    @AfterAll
    static void stopRenderer() {
        if (renderer != null) {
            renderer.close();
        }
    }

    @Test
    void everyFrameDrawnReportsTheGpuTimeItTook() throws Exception {
        List<Double> millis = new CopyOnWriteArrayList<>();
        List<Thread> threads = new CopyOnWriteArrayList<>();
        renderer.setOnGpuTime(ms -> {
            millis.add(ms);
            threads.add(Thread.currentThread());
        });
        try {
            int frames = 6;
            for (int i = 0; i < frames; i++) {
                capture.take(renderer, FRAME).get(20, TimeUnit.SECONDS);
            }
            // Results come back a frame or more late; once the GPU has finished, every one of them is collected.
            finishGpuTimes();

            assertThat(millis).as("one time per frame").hasSize(frames);
            assertThat(millis).allSatisfy(ms -> assertThat(ms).isPositive().isLessThan(10_000.0));
            assertThat(threads).extracting(Thread::getName).containsOnly("andysdice-render");
        } finally {
            renderer.setOnGpuTime(null);
        }
    }

    @Test
    void framesDrawnWithNoListenerAreNotReportedLater() throws Exception {
        renderer.setOnGpuTime(null);
        capture.take(renderer, FRAME).get(20, TimeUnit.SECONDS);
        // Whatever that frame left on the GPU is finished and collected now, with no listener to hear it.
        finishGpuTimes();
        List<Double> millis = new CopyOnWriteArrayList<>();
        renderer.setOnGpuTime(millis::add);
        try {
            // And nothing is still to come: a listener set now hears nothing, even once the GPU is idle.
            finishGpuTimes();

            assertThat(millis).isEmpty();
        } finally {
            renderer.setOnGpuTime(null);
        }
    }

    /** Waits for the GPU to finish every frame drawn so far and hands their times over, on the render thread. */
    private static void finishGpuTimes() throws Exception {
        renderer.submit(() -> {
            renderer.finishGpuTimes();
            return null;
        }).get(20, TimeUnit.SECONDS);
    }
}
