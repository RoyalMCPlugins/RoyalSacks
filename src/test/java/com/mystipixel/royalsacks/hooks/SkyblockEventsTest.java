package com.mystipixel.royalsacks.hooks;

import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.sack.SackService;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Stand-ins with the same method names as RoyalSkyblock's events, which SkyblockEvents reads by reflection. */
class SkyblockEventsTest {

    public static final class PreSwitch extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        private final Player player;
        private final boolean forced;
        boolean cancelled;
        String deny;

        PreSwitch(Player player, boolean forced) {
            this.player = player;
            this.forced = forced;
        }

        public Player getPlayer() { return player; }
        public boolean isForced() { return forced; }
        public void setCancelled(boolean cancel) { cancelled = cancel; }
        public void setDenyMessage(String text) { deny = text; }
        @Override public HandlerList getHandlers() { return HANDLERS; }
    }

    public static final class Payout extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        private final Player player;
        private final UUID from;
        private final UUID to;

        Payout(Player player, UUID from, UUID to) {
            this.player = player;
            this.from = from;
            this.to = to;
        }

        public Player getPlayer() { return player; }
        public UUID getFromProfile() { return from; }
        public UUID getToProfile() { return to; }
        @Override public HandlerList getHandlers() { return HANDLERS; }
    }

    public static final class Claim extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        private final Player player;
        private final UUID profile;
        private final UUID former;

        Claim(Player player, UUID profile, UUID former) {
            this.player = player;
            this.profile = profile;
            this.former = former;
        }

        public Player getPlayer() { return player; }
        public UUID getProfileId() { return profile; }
        public UUID getFormerMember() { return former; }
        @Override public HandlerList getHandlers() { return HANDLERS; }
    }

    public static final class Deleted extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        private final UUID profile;
        private final UUID owner;

        Deleted(UUID profile, UUID owner) {
            this.profile = profile;
            this.owner = owner;
        }

        public UUID getProfileId() { return profile; }
        public UUID getOwner() { return owner; }
        @Override public HandlerList getHandlers() { return HANDLERS; }
    }

    private final UUID id = UUID.randomUUID();
    private SackService service;
    private Player player;
    private SkyblockEvents events;

    @BeforeEach
    void setUp() {
        service = mock(SackService.class);
        when(service.perProfile()).thenReturn(true);
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        Plugin plugin = mock(Plugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        MessageManager messages = mock(MessageManager.class);
        when(messages.get("busy")).thenReturn("&eStill working on your last request.");
        events = new SkyblockEvents(plugin, service, messages);
    }

    @Test
    void aSwitchWaitsForAWithdrawalInFlight() {
        when(service.busy(id)).thenReturn(true);
        PreSwitch asked = new PreSwitch(player, false);
        events.preSwitch(asked);
        assertTrue(asked.cancelled);
        assertEquals("&eStill working on your last request.", asked.deny);

        PreSwitch forced = new PreSwitch(player, true);
        events.preSwitch(forced);
        assertFalse(forced.cancelled, "a forced switch can't be stopped");
    }

    @Test
    void aPayoutMovesTheCoopSacksWithTheirSizes() {
        UUID coop = UUID.randomUUID();
        UUID solo = UUID.randomUUID();
        events.payout(new Payout(player, coop, solo));
        verify(service).move(new SackKey(id, coop.toString()), new SackKey(id, solo.toString()), true);
    }

    @Test
    void aForfeitClaimMovesContentsToTheClaimer() {
        UUID coop = UUID.randomUUID();
        UUID former = UUID.randomUUID();
        events.claim(new Claim(player, coop, former));
        verify(service).move(new SackKey(former, coop.toString()), new SackKey(id, coop.toString()), false);
    }

    @Test
    void aDeletedProfileLosesOnlyTheOwnersSacks() {
        UUID profile = UUID.randomUUID();
        events.deleted(new Deleted(profile, id));
        verify(service).delete(new SackKey(id, profile.toString()), "profile deleted");
    }

    @Test
    void nothingMovesWhenSacksAreNotScopedByProfile() {
        when(service.perProfile()).thenReturn(false);
        events.payout(new Payout(player, UUID.randomUUID(), UUID.randomUUID()));
        verify(service, never()).move(any(), any(), anyBoolean());
    }
}
