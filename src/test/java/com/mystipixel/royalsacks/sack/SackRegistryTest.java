package com.mystipixel.royalsacks.sack;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SackRegistryTest {

    private static SackDefinition parse(String id, String yaml, List<String> warnings) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return SackRegistry.parse(id, config, warnings::add);
    }

    @Test
    void readsItemsTiersAndCosts() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackDefinition sack = parse("agronomy", """
                display: "&aAgronomy"
                items: [Wheat, minecraft:carrot, ecoitems:enchanted_wheat, wheat]
                tiers:
                  small: { capacity: 100 }
                  medium: { display: Medium, capacity: 1000, cost: { coins: 50, items: ["ecoitems:enchanted_leather 4", "diamond"] } }
                """, warnings);
        assertEquals(List.of("wheat", "carrot", "ecoitems:enchanted_wheat"), sack.items());
        assertEquals("wheat", sack.icon(), "the icon defaults to the first item");
        assertEquals(2, sack.tiers().size());
        SackDefinition.Tier medium = sack.tiers().get(1);
        assertEquals(50, medium.coins());
        assertEquals(List.of(new SackDefinition.ItemCost("ecoitems:enchanted_leather", 4),
                new SackDefinition.ItemCost("diamond", 1)), medium.items());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void aTierThatDoesNotGrowIsSkipped() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackDefinition sack = parse("x", """
                items: [stone]
                tiers:
                  a: { capacity: 100 }
                  b: { capacity: 100 }
                  c: { capacity: 200 }
                """, warnings);
        assertEquals(List.of(100L, 200L), sack.tiers().stream().map(SackDefinition.Tier::capacity).toList());
        assertEquals(1, warnings.size());
    }

    @Test
    void aSackWithoutItemsOrTiersIsSkipped() throws Exception {
        List<String> warnings = new ArrayList<>();
        assertNull(parse("a", "tiers: { s: { capacity: 1 } }", warnings));
        assertNull(parse("b", "items: [stone]", warnings));
        assertEquals(2, warnings.size());
    }

    @Test
    void anItemBelongsToTheFirstSackThatListsIt() {
        SackDefinition.Tier tier = new SackDefinition.Tier("S", 10, 0, List.of());
        SackDefinition first = new SackDefinition("first", "First", "stone", List.of("stone", "dirt"), List.of(tier));
        SackDefinition second = new SackDefinition("second", "Second", "stone", List.of("stone", "sand"), List.of(tier));
        List<String> warnings = new ArrayList<>();
        SackRegistry registry = SackRegistry.of(List.of(first, second), warnings::add);
        assertEquals("first", registry.sackOf("stone").id());
        assertEquals(List.of("sand"), registry.get("second").items());
        assertSame(registry.get("second"), registry.sackOf("sand"));
        assertEquals(1, warnings.size());
    }

    @Test
    void vanillaIdsLoseTheirNamespaceAndCase() {
        assertEquals("wheat", SackRegistry.normalize(" Minecraft:WHEAT "));
        assertEquals("ecoitems:Enchanted_Wheat", SackRegistry.normalize("ecoitems:Enchanted_Wheat"));
    }

    @Test
    void aFreeFirstTierIsUnlockedForEveryone() {
        SackDefinition.Tier free = new SackDefinition.Tier("S", 10, 0, List.of());
        SackDefinition.Tier paid = new SackDefinition.Tier("M", 100, 5, List.of());
        SackDefinition freeStart = new SackDefinition("a", "A", "stone", List.of("stone"), List.of(free, paid));
        SackDefinition paidStart = new SackDefinition("b", "B", "dirt", List.of("dirt"), List.of(paid));
        assertEquals(1, freeStart.effectiveTier(0));
        assertEquals(10, freeStart.capacity(freeStart.effectiveTier(0)));
        assertEquals(0, paidStart.effectiveTier(0));
        assertEquals(0, paidStart.capacity(0));
        assertSame(paid, freeStart.next(1));
        assertNull(freeStart.next(2));
        assertEquals(2, freeStart.effectiveTier(7), "a stored tier above the configured ones is capped");
    }

    @Test
    void roomIsCapacityLessWhatIsStored() {
        SackDefinition.Tier small = new SackDefinition.Tier("S", 10, 0, List.of());
        SackDefinition sack = new SackDefinition("a", "A", "stone", List.of("stone", "dirt"), List.of(small));
        SackState state = new SackState(java.util.Map.of("stone", 7L), java.util.Map.of());
        assertEquals(3, state.room(sack, "stone"));
        assertEquals(10, state.room(sack, "dirt"));
        state.add("stone", 5);
        assertEquals(0, state.room(sack, "stone"));
        assertEquals(12, state.total(sack));
        state.add("stone", -12);
        assertEquals(0, state.amount("stone"));
    }

    @Test
    void bundledSacksLoadCleanlyWithEnchantedForms() {
        List<String> warnings = new ArrayList<>();
        SackRegistry registry = SackRegistry.load(new File("src/main/resources/sacks"), warnings::add);
        assertTrue(warnings.isEmpty(), "an item listed in two bundled sacks: " + warnings);
        assertEquals(5, registry.all().size());
        assertEquals("mining", registry.sackOf("ecoitems:enchanted_cobblestone").id());
        assertSame(registry.sackOf("wheat"), registry.sackOf("ecoitems:enchanted_hay_bale"));
    }

    @Test
    void readsAnOptionalPermission() throws Exception {
        List<String> warnings = new ArrayList<>();
        String tiers = "tiers:\n  small: { capacity: 10 }\n";
        assertEquals("royalsacks.sack.mining",
                parse("mining", "items: [stone]\npermission: ' royalsacks.sack.mining '\n" + tiers, warnings).permission());
        assertNull(parse("open", "items: [stone]\n" + tiers, warnings).permission());
        assertNull(parse("blank", "items: [stone]\npermission: ''\n" + tiers, warnings).permission());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void theSameCostItemListedTwiceIsOneCostOfBoth() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackDefinition sack = parse("mining", """
                items: [cobblestone]
                tiers:
                  small: { capacity: 100, cost: { items: ["diamond 64", "iron_ingot 2", "Diamond 64"] } }
                """, warnings);
        assertEquals(List.of(new SackDefinition.ItemCost("diamond", 128), new SackDefinition.ItemCost("iron_ingot", 2)),
                sack.tiers().get(0).items());
    }

    private static SackRegistry registryOf(List<String> warnings, String... yamls) throws Exception {
        List<SackDefinition> sacks = new ArrayList<>();
        for (int n = 0; n < yamls.length; n++) {
            sacks.add(parse("s" + n, yamls[n], warnings));
        }
        return SackRegistry.of(sacks, warnings::add);
    }

    @Test
    void readsCompactRulesAndDropsBadOnes() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackRegistry registry = registryOf(warnings, """
                items: [cobblestone, "ecoitems:enchanted_cobblestone", stone, dirt]
                tiers: { small: { capacity: 100 } }
                compact:
                  cobblestone: { into: "ecoitems:enchanted_cobblestone", amount: 160 }
                  stone: { into: diamond, amount: 9 }
                  dirt: { into: dirt, amount: 9 }
                  gravel: { into: stone, amount: 9 }
                """);
        assertEquals(new SackDefinition.Compact("ecoitems:enchanted_cobblestone", 160), registry.compactOf("cobblestone"));
        assertNull(registry.compactOf("stone"), "diamond is in no sack");
        assertNull(registry.compactOf("dirt"), "into itself");
        assertNull(registry.compactOf("gravel"), "not in the sack");
        assertEquals(3, warnings.size());
    }

    @Test
    void aCompactLoopIsCut() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackRegistry registry = registryOf(warnings, """
                items: [a, b]
                tiers: { small: { capacity: 100 } }
                compact:
                  a: { into: b, amount: 2 }
                  b: { into: a, amount: 2 }
                """);
        assertTrue(registry.compactOf("a") == null || registry.compactOf("b") == null);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("leads back")));
    }

    @Test
    void aRuleLeadingIntoALoopIsKept() throws Exception {
        List<String> warnings = new ArrayList<>();
        SackRegistry registry = registryOf(warnings, """
                items: [a, b, c]
                tiers: { small: { capacity: 100 } }
                compact:
                  a: { into: b, amount: 2 }
                  b: { into: c, amount: 2 }
                  c: { into: b, amount: 2 }
                """);
        assertEquals(new SackDefinition.Compact("b", 2), registry.compactOf("a"));
        assertTrue(registry.compactOf("b") == null || registry.compactOf("c") == null);
    }
}
