package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.sound.ScreenProjection;
import io.github.evildarkarchon.andysdice.sound.SinkException;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import io.github.evildarkarchon.andysdice.sound.SoundThrow;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Synchronous test-only {@link SoundOutput} stand-in that captures calls at the sound seam without starting an audio
 * thread, decoding WAV samples, or opening an OS sound device.
 */
final class FakeSoundOutput implements SoundOutput {

    private final List<List<SoundThrow>> plays = new ArrayList<>();
    private final List<ScreenProjection> projections = new ArrayList<>();
    private volatile SoundOutput.Listener unavailable;
    private double volume = SoundOutput.DEFAULT_VOLUME;
    private boolean muted;
    private int closes;
    private Runnable onClose = () -> {};

    /**
     * Binds this stand-in to the session's {@link SoundOutput.Listener} and returns it. Matches
     * {@link Clatter.Starter} via {@code sound::start}.
     *
     * @param clock the playback clock
     * @param soundVariation the sound variation generator
     * @param unavailable told when no audio device can be opened
     * @return this sound output
     */
    SoundOutput start(PlaybackClock clock, RandomGenerator soundVariation, SoundOutput.Listener unavailable) {
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(soundVariation, "soundVariation");
        this.unavailable = Objects.requireNonNull(unavailable, "unavailable");
        return this;
    }

    /**
     * Returns a fresh {@link FakeSoundOutput} bound to {@code unavailable}. Matches {@link Clatter.Starter} via
     * {@code FakeSoundOutput::silent} for tests that do not inspect sound.
     *
     * @param clock the playback clock
     * @param soundVariation the sound variation generator
     * @param unavailable told when no audio device can be opened
     * @return a fresh synchronous stand-in sound output
     */
    static SoundOutput silent(PlaybackClock clock, RandomGenerator soundVariation, SoundOutput.Listener unavailable) {
        return new FakeSoundOutput().start(clock, soundVariation, unavailable);
    }

    /**
     * Fires the captured {@link SoundOutput.Listener#unavailable(SinkException)} callback on the calling thread,
     * letting tests simulate a missing audio device from off the JavaFX Application Thread as the audio thread does.
     *
     * @param cause why the device could not be opened
     * @throws IllegalStateException if this output has not yet been bound via {@link #start}
     */
    void triggerUnavailable(SinkException cause) {
        Objects.requireNonNull(cause, "cause");
        SoundOutput.Listener listener = unavailable;
        if (listener == null) {
            throw new IllegalStateException("FakeSoundOutput has not been started");
        }
        listener.unavailable(cause);
    }

    @Override
    public void play(List<SoundThrow> throwsOf) {
        plays.add(List.copyOf(throwsOf));
    }

    @Override
    public void setVolume(double volume) {
        if (!(volume >= 0 && volume <= 1)) {
            throw new IllegalArgumentException("volume out of range: " + volume);
        }
        this.volume = volume;
    }

    @Override
    public double volume() {
        return volume;
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted = muted;
    }

    @Override
    public boolean muted() {
        return muted;
    }

    @Override
    public void setProjection(ScreenProjection projection) {
        projections.add(Objects.requireNonNull(projection, "projection"));
    }

    @Override
    public void close() {
        closes++;
        onClose.run();
    }

    /**
     * Registers an action to run whenever {@link #close()} is invoked, so tests can assert state at the moment the
     * sound output closes.
     *
     * @param action the callback to run on {@link #close()}
     * @return this sound output
     */
    FakeSoundOutput onClose(Runnable action) {
        this.onClose = Objects.requireNonNull(action, "action");
        return this;
    }

    /**
     * Returns every Throw batch handed to {@link #play}, in call order.
     *
     * @return immutable snapshot of queued Throw batches
     */
    List<List<SoundThrow>> plays() {
        return List.copyOf(plays);
    }

    /**
     * Returns every {@link ScreenProjection} handed to {@link #setProjection}, in call order.
     *
     * @return immutable snapshot of recorded projections
     */
    List<ScreenProjection> projections() {
        return List.copyOf(projections);
    }

    /**
     * Returns whether {@link #close()} has been called.
     *
     * @return {@code true} after {@link #close()}
     */
    boolean closed() {
        return closes > 0;
    }

    /**
     * Returns how many times {@link #close()} has been called.
     *
     * @return the number of {@link #close()} invocations
     */
    int closes() {
        return closes;
    }
}
