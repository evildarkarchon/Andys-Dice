package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.sound.ScreenProjection;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import io.github.evildarkarchon.andysdice.sound.SoundThrow;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Synchronous test-only {@link SoundOutput} stand-in that captures calls at the sound seam without starting an audio
 * thread or opening an OS sound device.
 */
final class FakeSoundOutput implements SoundOutput {

    private final List<List<SoundThrow>> plays = new ArrayList<>();
    private final List<ScreenProjection> projections = new ArrayList<>();
    private double volume = SoundOutput.DEFAULT_VOLUME;
    private boolean muted;
    private boolean closed;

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
        closed = true;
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
        return closed;
    }
}
