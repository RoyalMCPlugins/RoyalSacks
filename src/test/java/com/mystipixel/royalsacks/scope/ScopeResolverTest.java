package com.mystipixel.royalsacks.scope;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ScopeResolverTest {

    @Test
    void theExpansionIsTheTextBeforeTheFirstUnderscore() {
        assertEquals("royalskyblock", ScopeResolver.expansionOf("%royalskyblock_profile_id%"));
        assertEquals("myprofiles", ScopeResolver.expansionOf("%MyProfiles_current%"));
    }

    @Test
    void anythingThatIsNotAPlaceholderHasNoExpansion() {
        assertNull(ScopeResolver.expansionOf(""));
        assertNull(ScopeResolver.expansionOf("royalskyblock_profile_id"));
        assertNull(ScopeResolver.expansionOf("%_profile%"));
        assertNull(ScopeResolver.expansionOf("%noseparator%"));
        assertNull(ScopeResolver.expansionOf(null));
    }

    @Test
    void perProfileModeSticksOnceTheExpansionHasBeenSeen() {
        org.junit.jupiter.api.Assertions.assertFalse(ScopeResolver.perProfile(false, false), "never seen: per-player");
        org.junit.jupiter.api.Assertions.assertTrue(ScopeResolver.perProfile(true, false));
        org.junit.jupiter.api.Assertions.assertTrue(ScopeResolver.perProfile(false, true),
                "an expansion unregistered at runtime must not fall back to the shared sack");
    }

    private static final class FakeSkyblock implements ScopeResolver.Profiles {
        boolean running = true;
        java.util.Map<java.util.UUID, java.util.UUID> active = new java.util.HashMap<>();

        @Override
        public boolean running() {
            return running;
        }

        @Override
        public java.util.UUID active(java.util.UUID player) {
            return active.get(player);
        }
    }

    private static org.bukkit.entity.Player player(java.util.UUID id) {
        org.bukkit.entity.Player player = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        org.mockito.Mockito.when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    @Test
    void withRoyalSkyblockTheProfileComesFromItEvenWithoutPlaceholderApiOrWithABlankSetting() {
        java.util.UUID id = java.util.UUID.randomUUID();
        java.util.UUID profile = java.util.UUID.randomUUID();
        for (String setting : new String[] {"%royalskyblock_profile_id%", "", "   "}) {
            for (boolean papi : new boolean[] {false, true}) {
                FakeSkyblock skyblock = new FakeSkyblock();
                skyblock.active.put(id, profile);
                java.util.List<String> warnings = new java.util.ArrayList<>();
                ScopeResolver resolver = new ScopeResolver(setting, null, warnings::add, papi, skyblock);
                org.junit.jupiter.api.Assertions.assertTrue(resolver.perProfile(), setting + "/" + papi);
                org.junit.jupiter.api.Assertions.assertTrue(resolver.byProfileId());
                assertEquals(profile.toString(), resolver.scopeFor(player(id)));
                assertNull(resolver.scopeFor(player(java.util.UUID.randomUUID())), "no profile loaded: no sacks");
                assertEquals(setting.isBlank() ? 1 : 0, warnings.size(), "a blank setting is reported once");
            }
        }
    }

    @Test
    void withoutRoyalSkyblockEachPlayerHasOneSet() {
        FakeSkyblock skyblock = new FakeSkyblock();
        skyblock.running = false;
        for (String setting : new String[] {"%royalskyblock_profile_id%", ""}) {
            ScopeResolver resolver = new ScopeResolver(setting, null, null, false, skyblock);
            org.junit.jupiter.api.Assertions.assertFalse(resolver.perProfile());
            assertEquals(ScopeResolver.GLOBAL, resolver.scopeFor(player(java.util.UUID.randomUUID())));
        }
    }

    @Test
    void royalSkyblockGoingAwayClosesTheSacksAndAReloadRemembersIt() {
        java.util.UUID id = java.util.UUID.randomUUID();
        FakeSkyblock skyblock = new FakeSkyblock();
        skyblock.active.put(id, java.util.UUID.randomUUID());
        ScopeResolver resolver = new ScopeResolver("", null, null, false, skyblock);
        resolver.scopeFor(player(id));
        skyblock.running = false;
        assertNull(resolver.scopeFor(player(id)), "never the shared set");
        ScopeResolver reloaded = new ScopeResolver("", resolver, null, false, skyblock);
        org.junit.jupiter.api.Assertions.assertTrue(reloaded.perProfile());
        assertNull(reloaded.scopeFor(player(id)));
    }

    @Test
    void whileRoyalSkyblockRunsAnyOtherPlaceholderIsIgnored() {
        java.util.UUID id = java.util.UUID.randomUUID();
        java.util.UUID profile = java.util.UUID.randomUUID();
        for (boolean papi : new boolean[] {true, false}) {
            FakeSkyblock skyblock = new FakeSkyblock();
            skyblock.active.put(id, profile);
            java.util.List<String> warnings = new java.util.ArrayList<>();
            ScopeResolver resolver = new ScopeResolver("%player_name%", null, warnings::add, papi, skyblock);
            org.junit.jupiter.api.Assertions.assertTrue(resolver.fromSkyblock());
            assertEquals(profile.toString(), resolver.scopeFor(player(id)));
            assertEquals(1, warnings.size());
            org.junit.jupiter.api.Assertions.assertTrue(warnings.get(0).contains("not used"));
        }
    }
}
