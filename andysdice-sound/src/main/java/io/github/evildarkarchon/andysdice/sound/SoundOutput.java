package io.github.evildarkarchon.andysdice.sound;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * The app's dice sound (ADR-0012 "Lifecycle", "Failure means silence"): the mixer on the one audio thread, with a
 * line opened for each Throw that has contacts to hear and closed once the last impact's tail has been heard, so no
 * idle stream keeps Windows from sleeping.
 *
 * <p>The audio thread loads the sample bank when it starts, then opens and closes the device once to learn whether
 * there is one. After that it waits for Throws. A Throw arriving while a line is open joins the sound already
 * playing; Reroll Throws and a queued Roll are just later Throws on the same clock.
 *
 * <p>Sound is optional, so nothing here ever fails the app: no device means silence, and the {@link Listener} is
 * told each time a line can't be opened (the app posts its one Notice). A device that stops taking sound mid-Throw
 * (a headset unplugged) drops the sound in flight; the default device is tried again, silently, at the next
 * Throw. A bank that can't be loaded means silence for the whole run.
 *
 * <p>Threads: {@link #play}, the setters and {@link #close} may be called from any thread.
 */
public interface SoundOutput extends AutoCloseable {

    /** The default volume (ADR-0012 "Controls"): 70%, unmuted. */
    double DEFAULT_VOLUME = 0.7;

    /** Told what happened to the device. */
    @FunctionalInterface
    interface Listener {
        /**
         * No line could be opened: at start-up, or for a Throw. Called on the audio thread, every time.
         *
         * @param cause why
         */
        void unavailable(SinkException cause);
    }

    /**
     * Starts the sound output on the default audio device, following {@code clock} on real time with the built-in
     * sample bank, the default A/V offset and the default shaping tunables. Call on the playback clock's thread.
     *
     * @param clock the playback clock to follow
     * @param soundRandom the sound generator: every variation choice draws from it and nothing else does
     * @param listener told when no device can be opened
     * @return the running output
     */
    static SoundOutput start(PlaybackClock clock, RandomGenerator soundRandom, Listener listener) {
        return start(clock, soundRandom, LineSink::open, listener);
    }

    /**
     * Starts the sound output with a supplied sink opener, following {@code clock} on real time with the built-in
     * sample bank, the default A/V offset and the default shaping tunables. Call on the playback clock's thread.
     *
     * @param clock the playback clock to follow
     * @param soundRandom the sound generator: every variation choice draws from it and nothing else does
     * @param opener opens a sink on the audio device
     * @param listener told when no device can be opened
     * @return the running output
     */
    static SoundOutput start(PlaybackClock clock, RandomGenerator soundRandom, AudioSink.Opener opener,
            Listener listener) {
        return AudioOutput.start(SampleBank::builtIn, soundRandom, clock, opener, listener, System::nanoTime,
                AudioOutput.DEFAULT_AUDIO_DELAY, MixerTunables.DEFAULTS, ImpactObserver.NONE);
    }

    /**
     * Starts the sound output on real time, with no A/V offset and the default tunables.
     *
     * @param bank loads the sample bank, on the audio thread ({@code SampleBank::builtIn} in the app)
     * @param soundRandom the sound generator: every variation choice draws from it and nothing else does
     * @param follower the playback clock as the audio thread sees it, on {@link System#nanoTime()}
     * @param opener opens a sink on the default device ({@code LineSink::open} in the app)
     * @param listener told when no device can be opened
     * @return the running output
     */
    static SoundOutput start(Callable<SampleBank> bank, RandomGenerator soundRandom, ClockFollower follower,
            AudioSink.Opener opener, Listener listener) {
        return start(bank, soundRandom, follower, opener, listener, System::nanoTime, AudioOutput.DEFAULT_AUDIO_DELAY,
                MixerTunables.DEFAULTS, ImpactObserver.NONE);
    }

    /**
     * Starts the sound output.
     *
     * @param bank loads the sample bank, on the audio thread
     * @param soundRandom the sound generator
     * @param follower the playback clock as the audio thread sees it, on {@code nanoTime}'s time base
     * @param opener opens a sink on the default device
     * @param listener told when no device can be opened
     * @param nanoTime the real-time source, read once per block
     * @param audioDelay the A/V offset: how much later than its playback moment each sound is heard
     * @param tunables the mixer's shaping numbers
     * @param observer told, on the audio thread, of every impact started and every event dropped
     * @return the running output
     */
    static SoundOutput start(Callable<SampleBank> bank, RandomGenerator soundRandom, ClockFollower follower,
            AudioSink.Opener opener, Listener listener, LongSupplier nanoTime, Duration audioDelay,
            MixerTunables tunables, ImpactObserver observer) {
        return AudioOutput.startLegacy(bank, soundRandom, follower, opener, listener, nanoTime, audioDelay, tunables,
                observer);
    }

    /**
     * Queues the Throws of a Roll to be heard, each at its place on the playback clock. If they have contacts and
     * no line is open, the audio thread opens one. After {@link #close}, or if the bank couldn't load, it does
     * nothing.
     *
     * @param throwsOf the accepted Attempts' Recordings, placed on the clock
     */
    void play(List<SoundThrow> throwsOf);

    /**
     * Sets the output volume; it applies to sound already playing.
     *
     * @param volume the linear gain, 0 to 1
     * @throws IllegalArgumentException if it is out of range
     */
    void setVolume(double volume);

    /**
     * Returns the output volume.
     *
     * @return the linear gain, 0 to 1; {@link #DEFAULT_VOLUME} until set
     */
    double volume();

    /**
     * Mutes or unmutes the output, from the next block.
     *
     * @param muted {@code true} to mute
     */
    void setMuted(boolean muted);

    /**
     * Tests whether the output is muted.
     *
     * @return {@code true} if it is
     */
    boolean muted();

    /**
     * Sets how contact points map across the screen; impacts starting from the next block are panned by it.
     *
     * @param projection the current camera's projection, an immutable snapshot
     */
    void setProjection(ScreenProjection projection);

    /**
     * Stops following the playback clock, stops the audio thread after the block it is on, closes any open line, and
     * waits briefly for the thread to end. What is still playing is dropped. Closing twice does nothing more.
     */
    @Override
    void close();
}
