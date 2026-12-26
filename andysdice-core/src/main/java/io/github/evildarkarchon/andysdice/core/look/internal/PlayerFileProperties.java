package io.github.evildarkarchon.andysdice.core.look.internal;

import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Shared BOM-safe {@code java.util.Properties} parser and typed value reader for {@code .diceset} and {@code .tray}
 * Player Files (ADR-0009, ADR-0010).
 *
 * <p>Strips at most one leading UTF-8 BOM ({@code U+FEFF}), trims keys and values with {@link String#strip()},
 * validates {@code format} uniformly across both kinds, ignores unknown keys, and falls back to defaults on
 * individual invalid values.
 */
public final class PlayerFileProperties {

    private static final String UTF8_BOM = "\uFEFF";

    private final Map<String, String> values;

    private PlayerFileProperties(Map<String, String> values) {
        this.values = values;
    }

    /**
     * Parses properties text and validates its {@code format} version against {@code supportedFormat}.
     *
     * @param kind human-readable kind name for error messages, such as {@code "Dice Set"} or {@code "Tray"}
     * @param identity the entry's identity, named in error messages
     * @param text the file's text, optionally starting with a single UTF-8 BOM
     * @param supportedFormat the highest {@code format} version this build reads
     * @return the parsed properties wrapper
     * @throws PlayerFileFormatException if the text isn't valid properties or {@code format} is missing, malformed,
     *     below 1, or newer than {@code supportedFormat}
     * @throws NullPointerException if {@code kind}, {@code identity}, or {@code text} is {@code null}
     */
    public static PlayerFileProperties parse(String kind, String identity, String text, int supportedFormat)
            throws PlayerFileFormatException {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(text, "text");

        String body = text.startsWith(UTF8_BOM) ? text.substring(1) : text;
        Properties properties = new Properties();
        try (StringReader reader = new StringReader(body)) {
            // From a Reader, not an InputStream: Properties reads streams as ISO-8859-1, and Player Files are UTF-8.
            properties.load(reader);
        } catch (IOException e) {
            // A StringReader never fails to read; load() only declares IOException for general readers.
            throw new UncheckedIOException(e);
        } catch (IllegalArgumentException e) {
            // Properties.load's complaint about malformed backslash-u escapes.
            throw new PlayerFileFormatException(kind + " " + identity + " is not a properties file: " + e.getMessage());
        }
        Map<String, String> normalized = normalize(properties);
        checkFormat(kind, identity, normalized, supportedFormat);
        return new PlayerFileProperties(normalized);
    }

    /**
     * Reads a key's stripped text value, returning {@code fallback} when absent or blank.
     *
     * @param key the property key
     * @param fallback the value to use when absent or blank
     * @return the stripped text or {@code fallback}
     */
    public String text(String key, String fallback) {
        String value = text(key);
        return value.isEmpty() ? fallback : value;
    }

    /**
     * Reads a key as a finite number within {@code [min, max]}, returning {@code fallback} otherwise.
     *
     * @param key the property key
     * @param fallback the default when absent, non-numeric, non-finite, or out of range
     * @param min the inclusive lower bound
     * @param max the inclusive upper bound
     * @return the parsed number or {@code fallback}
     */
    public double number(String key, double fallback, double min, double max) {
        String value = text(key);
        if (value.isEmpty()) {
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) && parsed >= min && parsed <= max ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Reads a key as an sRGB {@code #rrggbb} colour, returning {@code fallback} when absent or invalid.
     *
     * @param key the property key
     * @param fallback the default colour
     * @return the parsed colour or {@code fallback}
     */
    public SrgbColour colour(String key, SrgbColour fallback) {
        return SrgbColour.parse(text(key)).orElse(fallback);
    }

    /**
     * Reads a key as an enum constant matched ignoring case ({@link Locale#ROOT}), returning {@code fallback} when
     * absent or unknown.
     *
     * @param <E> the enum type
     * @param key the property key
     * @param enumType the enum class to match against
     * @param fallback the default constant
     * @return the matching enum constant or {@code fallback}
     */
    public <E extends Enum<E>> E kind(String key, Class<E> enumType, E fallback) {
        String value = text(key);
        if (value.isEmpty()) {
            return fallback;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (E constant : enumType.getEnumConstants()) {
            if (constant.name().toLowerCase(Locale.ROOT).equals(lower)) {
                return constant;
            }
        }
        return fallback;
    }

    private String text(String key) {
        return values.getOrDefault(key, "");
    }

    private static Map<String, String> normalize(Properties properties) {
        Map<String, String> normalized = new HashMap<>(properties.size());
        // Sort raw keys so Hashtable iteration order never affects precedence between padded variants,
        // and let an exact (unpadded) key always override any whitespace-padded variant.
        List<String> rawKeys = new ArrayList<>(properties.stringPropertyNames());
        Collections.sort(rawKeys);
        for (String rawKey : rawKeys) {
            String key = rawKey.strip();
            if (key.isEmpty()) {
                continue;
            }
            String value = properties.getProperty(rawKey, "").strip();
            if (rawKey.equals(key)) {
                normalized.put(key, value);
            } else {
                normalized.putIfAbsent(key, value);
            }
        }
        return Map.copyOf(normalized);
    }

    private static void checkFormat(String kind, String identity, Map<String, String> values, int supportedFormat)
            throws PlayerFileFormatException {
        String format = values.getOrDefault("format", "");
        if (format.isEmpty()) {
            throw new PlayerFileFormatException(kind + " " + identity + " has no format");
        }
        int version;
        try {
            version = Integer.parseInt(format);
        } catch (NumberFormatException e) {
            throw new PlayerFileFormatException(
                    kind + " " + identity + " has format '" + format + "', which is not a version");
        }
        if (version > supportedFormat) {
            throw new PlayerFileFormatException(kind + " " + identity + " has format " + version
                    + ", newer than this version of Andy's Dice reads (" + supportedFormat + ")");
        }
        if (version < 1) {
            throw new PlayerFileFormatException(
                    kind + " " + identity + " has format " + version + ", which is not a version");
        }
    }
}
