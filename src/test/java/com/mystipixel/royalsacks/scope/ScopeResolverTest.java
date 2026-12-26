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

    @Test
    void onlyAnotherPluginsPlaceholderWithPlaceholderApiCounts() {
        org.junit.jupiter.api.Assertions.assertTrue(new ScopeResolver("%myprofiles_current%", null, null, true).otherProfilePlugin());
        org.junit.jupiter.api.Assertions.assertFalse(new ScopeResolver("%myprofiles_current%", null, null, false).otherProfilePlugin());
        org.junit.jupiter.api.Assertions.assertFalse(new ScopeResolver("%royalskyblock_profile_id%", null, null, true).otherProfilePlugin());
        org.junit.jupiter.api.Assertions.assertFalse(new ScopeResolver("", null, null, true).otherProfilePlugin());
        org.bukkit.entity.Player player = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        assertEquals(ScopeResolver.GLOBAL, new ScopeResolver("", null, null, true).scopeFor(player));
        assertEquals(ScopeResolver.GLOBAL, new ScopeResolver("%royalskyblock_profile_id%", null, null, true).scopeFor(player));
    }

    @Test
    void whileRoyalSkyblockRunsASettingOtherThanItsOwnIsReportedOnce() {
        for (String setting : new String[] {"", "%player_name%"}) {
            java.util.List<String> warnings = new java.util.ArrayList<>();
            ScopeResolver resolver = new ScopeResolver(setting, null, warnings::add, true);
            resolver.skyblockRuns();
            resolver.skyblockRuns();
            ScopeResolver reloaded = new ScopeResolver(setting, resolver, warnings::add, true);
            reloaded.skyblockRuns();
            assertEquals(1, warnings.size(), setting);
            org.junit.jupiter.api.Assertions.assertTrue(warnings.get(0).contains("not used"));
        }
        java.util.List<String> none = new java.util.ArrayList<>();
        new ScopeResolver("%royalskyblock_profile_id%", null, none::add, true).skyblockRuns();
        org.junit.jupiter.api.Assertions.assertTrue(none.isEmpty());
    }
}
