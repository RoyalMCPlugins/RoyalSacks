package com.mystipixel.royalsacks.util;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpgradeNotesTest {

    private static YamlConfiguration yaml(String text) throws InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(text);
        return y;
    }

    @Test
    void listsBundledItemsNoSackHolds() throws Exception {
        YamlConfiguration mining = yaml("items:\n  - cobblestone\n  - cobbled_deepslate\n");
        YamlConfiguration combat = yaml("items:\n  - Leather\n  - feather\n");
        List<String> missing = UpgradeNotes.missingItems(List.of(mining, combat),
                Set.of("cobblestone", "feather", "diamond"));
        assertEquals(List.of("cobbled_deepslate", "leather"), missing);
    }

    @Test
    void listsButtonsTheServerFileLacks() throws Exception {
        YamlConfiguration bundled = yaml("main:\n  insert: {slot: 28}\n  sell: {slot: 34}\n"
                + "sack:\n  insert: {slot: 47}\n  sell: {slot: 51}\n");
        YamlConfiguration server = yaml("main:\n  close: {slot: 49}\n  sell: {slot: -1}\nsack:\n  back: {slot: 48}\n");
        server.setDefaults(bundled);
        assertEquals(List.of("main.insert", "sack.insert", "sack.sell"), UpgradeNotes.missingButtons(bundled, server));
    }

    @Test
    void quietWhenNothingIsMissing() {
        List<String> lines = new ArrayList<>();
        UpgradeNotes.log(List.of(), List.of(), lines::add);
        assertTrue(lines.isEmpty());
    }
}
