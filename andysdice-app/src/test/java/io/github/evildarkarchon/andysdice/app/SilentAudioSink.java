package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.sound.AudioSink;
import java.util.Objects;

/**
 * Test-only {@link AudioSink} that accepts rendered blocks silently without opening an OS sound device and without
 * failing (so {@link Clatter} never posts a "No audio device" {@link Notice}).
 */
final class SilentAudioSink implements AudioSink {

    private SilentAudioSink() {}

    /**
     * Opens a silent audio sink. Matches {@link AudioSink.Opener} via {@code SilentAudioSink::open}.
     *
     * @return an open silent sink
     */
    static AudioSink open() {
        return new SilentAudioSink();
    }

    @Override
    public int queuedFrames() {
        return 0;
    }

    @Override
    public void write(short[] block) {
        Objects.requireNonNull(block, "block");
    }

    @Override
    public void close() {
        // Nothing to release; idempotent.
    }
}
