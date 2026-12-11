package io.github.evildarkarchon.andysdice.sound;

import static io.github.evildarkarchon.andysdice.sound.Synthetic.floorHit;
import static io.github.evildarkarchon.andysdice.sound.Synthetic.recording;
import static io.github.evildarkarchon.andysdice.sound.Synthetic.throwOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The app's sound output (ADR-0012 "Lifecycle", "Failure means silence"): the bank loads on the one audio thread,
 * a line opens for a Throw that has contacts to hear and closes once the last impact's tail has been heard, and a
 * missing or failed device means silence, tried again at the next Throw.
 */
class SoundOutputTest {

    private static final long MS = 1_000_000L;

    /** Real time as the audio thread sees it: each block written moves it on 10 ms, as a device would. */
    private final AtomicLong now = new AtomicLong();
    private final FakeOpener opener = new FakeOpener();
    private final List<SinkException> unavailable = new CopyOnWriteArrayList<>();
    private SoundOutput output;

    /** A sink that keeps every block, queues nothing and can be told to fail. */
    private final class FakeSink implements AudioSink {
        final List<short[]> blocks = new CopyOnWriteArrayList<>();
        volatile boolean closed;
        volatile int failAfter = Integer.MAX_VALUE;

        @Override
        public int queuedFrames() {
            return 0;
        }

        @Override
        public void write(short[] block) throws SinkException {
            if (blocks.size() >= failAfter) {
                throw new SinkException("unplugged", null);
            }
            blocks.add(block.clone());
            now.addAndGet(10 * MS);
        }

        @Override
        public void close() {
            closed = true;
        }

        boolean heardSomething() {
            return blocks.stream().anyMatch(block -> Synthetic.onset(block, 0) >= 0);
        }
    }

    /** Opens fake sinks, or fails as a machine with no device does. */
    private static final class FakeOpener implements AudioSink.Opener {
        final List<FakeSink> sinks = new CopyOnWriteArrayList<>();
        final AtomicInteger attempts = new AtomicInteger();
        volatile boolean noDevice;
        volatile int failNextAfter = Integer.MAX_VALUE;
        private SoundOutputTest test;

        @Override
        public AudioSink open() throws SinkException {
            attempts.incrementAndGet();
            if (noDevice) {
                throw new SinkException("no device", null);
            }
            FakeSink sink = test.new FakeSink();
            sink.failAfter = failNextAfter;
            failNextAfter = Integer.MAX_VALUE;
            sinks.add(sink);
            return sink;
        }
    }

    private SoundOutput start(Callable<SampleBank> bank) {
        opener.test = this;
        PlaybackClock clock = new PlaybackClock();
        output = AudioOutput.start(bank, new SplittableRandom(3), clock, opener, unavailable::add, now::get,
                AudioOutput.DEFAULT_AUDIO_DELAY, MixerTunables.DEFAULTS, ImpactObserver.NONE);
        return output;
    }

    private SoundOutput start() {
        return start(() -> Synthetic.bankOf(Synthetic.constant(0.5f, 480)));
    }

    @AfterEach
    void close() {
        if (output != null) {
            output.close();
        }
    }

    /** A Throw with one floor contact early enough to be heard before the follower stops carrying time on. */
    private static SoundThrow clatter() {
        return throwOf(recording(1, 0.08f, List.of(floorHit(0.02f, 0, 1f))), 0);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waited 10 s").isLessThan(deadline);
            // A poll, not a wait on time: the conditions are the fake sink's state as the audio thread leaves it
            // (opened, written to, closed), which SoundOutput signals nowhere a test could block on.
            Thread.sleep(1);
        }
    }

    @Test
    void theBankLoadsOnTheAudioThreadAndTheDeviceIsTriedOnceAtStartUp() throws Exception {
        AtomicReference<String> loadedOn = new AtomicReference<>();
        start(() -> {
            loadedOn.set(Thread.currentThread().getName());
            return Synthetic.bankOf(Synthetic.constant(0.5f, 480));
        });

        await(() -> opener.sinks.size() == 1 && opener.sinks.getFirst().closed);
        assertThat(loadedOn.get()).isEqualTo(AudioOutput.THREAD_NAME);
        assertThat(opener.sinks.getFirst().blocks).as("the probe plays nothing").isEmpty();
        assertThat(unavailable).isEmpty();
    }

    @Test
    void aThrowOpensTheLineWhichClosesOnceTheLastImpactsTailHasBeenHeard() throws Exception {
        start();
        await(() -> opener.attempts.get() == 1);

        output.play(List.of(clatter()));

        await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);
        FakeSink line = opener.sinks.get(1);
        assertThat(line.heardSomething()).isTrue();
        assertThat(Synthetic.onset(line.blocks.getLast(), 0)).as("closed after the tail, not during it")
                .isEqualTo(-1);
        assertThat(line.blocks).as("not kept open once idle").hasSizeLessThan(20);
    }

    @Test
    void aThrowWithNoContactsToHearOpensNoLine() throws Exception {
        start();
        await(() -> opener.attempts.get() == 1);

        output.play(List.of(throwOf(recording(1, 0.08f, List.of()), 0)));
        output.play(List.of(clatter()));

        await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);
        assertThat(opener.attempts.get()).as("the probe, then only the Throw with a contact").isEqualTo(2);
    }

    @Test
    void noDeviceMeansSilenceAndIsTriedAgainAtEachThrow() throws Exception {
        opener.noDevice = true;
        start();
        await(() -> unavailable.size() == 1);

        output.play(List.of(clatter()));
        await(() -> unavailable.size() == 2);
        opener.noDevice = false;
        output.play(List.of(clatter()));

        await(() -> opener.sinks.size() == 1 && opener.sinks.getFirst().closed);
        assertThat(opener.attempts.get()).isEqualTo(3);
        assertThat(opener.sinks.getFirst().heardSomething()).as("the device that came back plays").isTrue();
        assertThat(unavailable).hasSize(2);
    }

    @Test
    void aSinkThatFailsMidThrowIsDroppedSilentlyAndTheDeviceIsTriedAgainAtTheNextThrow() throws Exception {
        start();
        await(() -> opener.attempts.get() == 1);
        opener.failNextAfter = 1;

        output.play(List.of(clatter()));
        await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);
        output.play(List.of(clatter()));

        await(() -> opener.sinks.size() == 3 && opener.sinks.get(2).closed);
        assertThat(opener.sinks.get(2).heardSomething()).isTrue();
        assertThat(unavailable).as("a lost device is retried silently").isEmpty();
    }

    @Test
    void mutedOutputIsSilentAndVolumeAndMuteSetBeforeTheBankLoadsStillApply() throws Exception {
        start();
        output.setMuted(true);
        output.setVolume(0.25);
        await(() -> opener.attempts.get() == 1);

        output.play(List.of(clatter()));

        await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);
        assertThat(opener.sinks.get(1).heardSomething()).isFalse();
        assertThat(output.muted()).isTrue();
        assertThat(output.volume()).isEqualTo(0.25);
    }

    @Test
    void volumeScalesTheOutput() throws Exception {
        List<Integer> peaks = new ArrayList<>();
        for (double volume : new double[] {1, 0.5}) {
            now.set(0);
            opener.sinks.clear();
            opener.attempts.set(0);
            start();
            output.setVolume(volume);
            await(() -> opener.attempts.get() == 1);
            output.play(List.of(clatter()));
            await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);
            peaks.add(opener.sinks.get(1).blocks.stream().flatMapToInt(b -> {
                int[] values = new int[b.length];
                for (int i = 0; i < b.length; i++) {
                    values[i] = Math.abs(b[i]);
                }
                return java.util.Arrays.stream(values);
            }).max().orElseThrow());
            output.close();
        }
        assertThat(peaks.get(1)).isCloseTo(peaks.get(0) / 2, org.assertj.core.api.Assertions.within(2));
    }

    @Test
    void aBankThatCantLoadMeansSilenceWithoutFailing() throws Exception {
        start(() -> {
            throw new java.io.IOException("missing slice");
        });

        output.play(List.of(clatter()));
        output.close();

        assertThat(opener.attempts.get()).isZero();
    }

    @Test
    void closingStopsTheAudioThread() throws Exception {
        AtomicReference<Thread> audio = new AtomicReference<>();
        start(() -> {
            audio.set(Thread.currentThread());
            return Synthetic.bankOf(Synthetic.constant(0.5f, 480));
        });
        await(() -> opener.attempts.get() == 1);

        output.close();

        assertThat(audio.get().isAlive()).isFalse();
        output.play(List.of(clatter()));
        assertThat(opener.attempts.get()).isEqualTo(1);
    }

    @Test
    void closingDetachesItsClockFollowerAndClosingTwiceIsIdempotent() throws Exception {
        opener.test = this;
        PlaybackClock clock = new PlaybackClock();
        AtomicInteger nanoReads = new AtomicInteger();
        output = AudioOutput.start(() -> Synthetic.bankOf(Synthetic.constant(0.5f, 480)), new SplittableRandom(3),
                clock, opener, unavailable::add, () -> {
                    nanoReads.incrementAndGet();
                    return now.get();
                }, AudioOutput.DEFAULT_AUDIO_DELAY, MixerTunables.DEFAULTS, ImpactObserver.NONE);
        await(() -> opener.sinks.size() == 1 && opener.sinks.getFirst().closed);

        int readsBeforeAdvance = nanoReads.get();
        clock.advance(0.01);
        assertThat(nanoReads.get()).as("clock advances update the follower while open")
                .isEqualTo(readsBeforeAdvance + 1);

        output.close();
        output.close();
        int readsAfterClose = nanoReads.get();

        clock.advance(0.01);
        clock.advance(0.02);

        assertThat(nanoReads.get()).as("clock advances no longer notify the follower after close")
                .isEqualTo(readsAfterClose);
        assertThat(opener.attempts.get()).as("clock advances after close trigger no audio activity")
                .isEqualTo(1);
    }

    @Test
    void publicStartLoadsBuiltInBankAndPlaysThroughAnInjectedOpener() throws Exception {
        final class PacedSink implements AudioSink {
            final List<short[]> blocks = new CopyOnWriteArrayList<>();
            volatile boolean closed;

            @Override
            public int queuedFrames() {
                return 0;
            }

            @Override
            public void write(short[] block) {
                blocks.add(block.clone());
                // Real System.nanoTime drives the public factory, so pace writes lightly like a real sink.
                LockSupport.parkNanos(2 * MS);
            }

            @Override
            public void close() {
                closed = true;
            }

            boolean heardSomething() {
                return blocks.stream().anyMatch(block -> Synthetic.onset(block, 0) >= 0);
            }
        }

        List<PacedSink> sinks = new CopyOnWriteArrayList<>();
        AudioSink.Opener pacedOpener = () -> {
            PacedSink sink = new PacedSink();
            sinks.add(sink);
            return sink;
        };

        PlaybackClock clock = new PlaybackClock();
        output = SoundOutput.start(clock, new SplittableRandom(3), pacedOpener, unavailable::add);
        assertThat(output.volume()).isEqualTo(SoundOutput.DEFAULT_VOLUME);
        assertThat(output.muted()).isFalse();

        await(() -> sinks.size() == 1 && sinks.getFirst().closed);
        assertThat(sinks.getFirst().blocks).as("the probe plays nothing").isEmpty();

        // A contact at 0.06 s (rest at 0.08 s) is within ClockFollower's 0.10 s extrapolation cap and within
        // lateTolerance (0.05 s) even if the built-in sample bank took longer than 0.10 s to load.
        output.play(List.of(throwOf(recording(1, 0.08f, List.of(floorHit(0.06f, 0, 1f))), 0)));

        await(() -> sinks.size() == 2 && sinks.get(1).closed);
        assertThat(sinks.get(1).heardSomething()).as("built-in sample bank rendered audible sound").isTrue();
        assertThat(unavailable).isEmpty();
    }

    @Test
    void throwsCarryingDistinctTraysPlayTheirFloorCategories() throws Exception {
        opener.test = this;
        PlaybackClock clock = new PlaybackClock();
        List<Impact> impacts = new CopyOnWriteArrayList<>();
        ImpactObserver observer = new ImpactObserver() {
            @Override
            public void started(Impact impact) {
                impacts.add(impact);
            }
        };
        output = AudioOutput.start(() -> Synthetic.bankOf(Synthetic.constant(0.5f, 480)), new SplittableRandom(3),
                clock, opener, unavailable::add, now::get, AudioOutput.DEFAULT_AUDIO_DELAY, MixerTunables.DEFAULTS,
                observer);
        await(() -> opener.sinks.size() == 1 && opener.sinks.getFirst().closed);

        Tray greenFelt = BuiltInTrays.find("01-green-felt").orElseThrow();
        Tray walnutBoard = BuiltInTrays.find("03-walnut-board").orElseThrow();

        SoundThrow feltThrow = new SoundThrow(recording(1, 0.08f, List.of(floorHit(0.02f, 0, 1f))),
                List.of(DieKind.D6), 0, greenFelt);
        output.play(List.of(feltThrow));
        await(() -> opener.sinks.size() == 2 && opener.sinks.get(1).closed);

        double secondStart = now.get() / 1e9;
        clock.advance(secondStart);
        SoundThrow walnutThrow = new SoundThrow(recording(1, 0.08f, List.of(floorHit(0.02f, 0, 1f))),
                List.of(DieKind.D6), secondStart, walnutBoard);
        output.play(List.of(walnutThrow));
        await(() -> opener.sinks.size() == 3 && opener.sinks.get(2).closed);

        assertThat(impacts).hasSize(2);
        assertThat(impacts.get(0).soundThrow()).isSameAs(feltThrow);
        assertThat(impacts.get(0).category()).isEqualTo(SoundCategory.FELT_FLOOR);
        assertThat(impacts.get(1).soundThrow()).isSameAs(walnutThrow);
        assertThat(impacts.get(1).category()).isEqualTo(SoundCategory.WOOD_FLOOR);
    }
}
