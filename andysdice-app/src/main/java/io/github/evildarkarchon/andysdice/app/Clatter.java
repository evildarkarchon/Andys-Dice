package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import io.github.evildarkarchon.andysdice.sound.SoundThrow;
import io.github.evildarkarchon.andysdice.sound.TraySounds;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.random.RandomGenerator;

/**
 * Dice clatter in the app (#59, spec §3.5, ADR-0012): the sound module's {@link SoundOutput} fed with every Throw of
 * each Roll as it starts to play, at its place on the playback clock, sounding like the Tray the Roll was thrown
 * into. Only contacts make sound; the Release, the reroll pickup and the UI give the output nothing to play.
 *
 * <p>No audio device means silence and one Notice for the run, however often the device is tried again.
 */
final class Clatter {

    /** Whether sound is muted (spec §3.2 "Settings tab"): unmuted by default. */
    static final Setting<Boolean> MUTED = Setting.flag("sound.muted", false);

    /** The volume, as a percentage (spec §3.2 "Settings tab"): 70% by default. */
    static final Setting<Integer> VOLUME = Setting.integer("sound.volume",
            (int) Math.round(SoundOutput.DEFAULT_VOLUME * 100), 0, 100);

    /** The Notice's title when no audio device can be opened (spec §3.2 "Notices"). */
    static final String NO_DEVICE_TITLE = "No audio device";

    /** The Notice's detail. */
    static final String NO_DEVICE_DETAIL = "Rolls are silent. Sound is tried again at each Roll.";

    /** Starts a {@link SoundOutput} for the app ({@link SoundOutput#start} in production, a fake in tests). */
    @FunctionalInterface
    interface Starter {
        /**
         * Starts the sound output following {@code clock}. Call on the playback clock's thread.
         *
         * @param clock the playback clock
         * @param soundVariation the sound generator (spec §5), never the Face Value or Release one
         * @param unavailable told when no audio device can be opened
         * @return the running output; close it when the session stops
         */
        SoundOutput start(PlaybackClock clock, RandomGenerator soundVariation, SoundOutput.Listener unavailable);
    }

    private Clatter() {}

    /**
     * Starts the app's sound output through {@code starter}, wiring {@code notices} so a missing audio device posts
     * {@link #NO_DEVICE_TITLE} at most once for the run. Call it on the clock's thread (the JavaFX Application
     * Thread).
     *
     * @param clock the playback clock
     * @param soundVariation the sound generator (spec §5), never the Face Value or Release one
     * @param starter starts the {@link SoundOutput}
     * @param notices where the one "No audio device" Notice goes
     * @return the running output; close it when the app stops
     */
    static SoundOutput output(PlaybackClock clock, RandomGenerator soundVariation, Starter starter, Notices notices) {
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(soundVariation, "soundVariation");
        Objects.requireNonNull(starter, "starter");
        Objects.requireNonNull(notices, "notices");
        AtomicBoolean noticed = new AtomicBoolean();
        // The output tells this on every failed try (at start-up and at each Throw); the Player hears of it once.
        SoundOutput.Listener unavailable = cause -> {
            if (noticed.compareAndSet(false, true)) {
                notices.post(NO_DEVICE_TITLE, NO_DEVICE_DETAIL);
            }
        };
        return Objects.requireNonNull(starter.start(clock, soundVariation, unavailable), "soundOutput");
    }

    /**
     * Feeds a roll controller's Throws to the sound output: each chain as its Roll's status becomes Playing, every
     * Throw at the clock time its Release plays, in the sound of the Tray the Roll was thrown into (#67), whatever
     * Tray has been picked since.
     *
     * @param controller the Roll session's roll controller
     * @param output the sound output
     */
    static void attach(RollController controller, SoundOutput output) {
        Objects.requireNonNull(output, "output");
        // Once per Playing: later snapshots while it plays (a Roll queued behind it) must not queue its sound again.
        controller.addStateListener(RollState.statusChanges(status -> {
            if (status instanceof RollStatus.Playing playing) {
                output.play(throwsOf(playing.chain(), playing.start()));
            }
        }));
    }

    /**
     * Places every Throw of a chain on the playback clock for the mixer, in the sound of the chain's Tray.
     *
     * @param chain the chain of Throws
     * @param start the clock's time at the chain's first Release
     * @return one Throw to hear per planned Throw, in order, each with its thrown Dice's kinds
     */
    static List<SoundThrow> throwsOf(ChainPlayback chain, double start) {
        TraySounds sounds = TraySounds.of(chain.tray());
        List<SoundThrow> throwsOf = new ArrayList<>();
        for (int k = 0; k < chain.throwCount(); k++) {
            throwsOf.add(new SoundThrow(chain.plan().throwChain().get(k).recording(), chain.thrownKinds(k),
                    start + chain.throwStart(k), sounds));
        }
        return throwsOf;
    }
}
