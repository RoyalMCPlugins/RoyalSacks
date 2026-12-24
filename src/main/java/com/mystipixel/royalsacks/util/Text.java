package com.mystipixel.royalsacks.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/**
 * Turns {@code &}-code strings (with {@code &#rrggbb} hex colours) from config into Adventure
 * {@link Component}s (the non-deprecated path),
 * with italics off by default so item names/lore render clean.
 */
public final class Text {

    // "&a" codes and "&#rrggbb" hex colours, so gradient item names keep every colour
    public static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexCharacter('#').hexColors().build();

    private Text() {
    }

    public static Component of(String legacy) {
        return LEGACY.deserialize(legacy == null ? "" : legacy).decoration(TextDecoration.ITALIC, false);
    }
}
