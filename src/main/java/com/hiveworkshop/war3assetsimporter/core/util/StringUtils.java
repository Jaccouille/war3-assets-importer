package com.hiveworkshop.war3assetsimporter.core.util;

import net.moonlightflower.wc3libs.bin.app.W3I;

/**
 * Formatting utilities for Warcraft 3 data types.
 */
public class StringUtils {

    /**
     * Formats the game version recorded in the map's W3I.
     *
     * <p>The four game-version fields only exist from W3I format version 28 (Reforged) onwards.
     * Older maps — including anything saved by a pre-Reforged editor or emitted by a third-party
     * build pipeline as format version 25 — leave them at their default of zero, which would
     * otherwise be rendered as a misleading "0.0.0.0".
     *
     * @return the dotted version, or {@code "n/a"} when the map records no game version
     */
    public static String buildGameVersionInfo(W3I w3i) {
        long major = w3i.getGameVersion_major();
        long minor = w3i.getGameVersion_minor();
        long rev = w3i.getGameVersion_rev();
        long build = w3i.getGameVersion_build();

        if (major == 0 && minor == 0 && rev == 0 && build == 0) {
            return "n/a";
        }

        return String.format("%d.%d.%d.%d", major, minor, rev, build);
    }
}
