package io.github.evildarkarchon.andysdice.core.look;

import java.io.IOException;
import java.io.Serial;

/**
 * A {@code .diceset} or {@code .tray} Player File that can't be read at all: its text isn't a properties file, or
 * its {@code format} is missing, isn't a version number, or is newer than this build reads (ADR-0009, ADR-0010).
 * Individual bad values never cause it; they fall back to their defaults.
 *
 * <p>An {@link IOException}, so callers reading a Player File handle I/O failures and format failures under one
 * parent type.
 */
public final class PlayerFileFormatException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates one.
     *
     * @param message what is wrong, naming the kind and identity
     */
    public PlayerFileFormatException(String message) {
        super(message);
    }
}
