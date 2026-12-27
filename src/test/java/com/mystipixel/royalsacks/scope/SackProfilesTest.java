package com.mystipixel.royalsacks.scope;

import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileListener;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.Skyblock;
import com.mystipixel.royalcommon.profile.testing.PretendSkyblock;
import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.MainQueue;
import com.mystipixel.royalsacks.sack.SackKey;
import com.mystipixel.royalsacks.storage.SackRows;
import com.mystipixel.royalsacks.storage.SackStorage;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The shared profile helper with RoyalSacks' own tables, on SQLite, with a pretend RoyalSkyblock. */
class SackProfilesTest {

    @TempDir
    Path dir;

    private SackStorage storage;
    private final Logger logger = Logger.getAnonymousLogger();
    private final MainQueue main = new MainQueue(task -> { }, logger);
    private DbExecutor db;
    private PretendSkyblock skyblock;
    private ProfileScope profiles;
    private final List<String> heard = new ArrayList<>();
    private final UUID ann = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void open() throws Exception {
        storage = SackStorage.sqlite(new File(dir.toFile(), "sacks.db"));
        db = new DbExecutor("Test", main, logger);
    }

    @AfterEach
    void close() {
        if (profiles != null) {
            profiles.stop();
        }
        db.shutdown(Duration.ofSeconds(5));
        storage.close();
    }

    private void start(Skyblock.State state) throws Exception {
        skyblock = new PretendSkyblock(state);
        profiles = ProfileScope.builder(new File(dir.toFile(), "plugins/RoyalSacks"), logger).skyblock(skyblock)
                .perPlayerWord(ScopeResolver.GLOBAL)
                .rows(new SackRows(storage, ScopeResolver.GLOBAL), storage.tx(), db, "royalsacks", "a")
                .listener(new ProfileListener() {
                    @Override
                    public void loaded(ProfileKey key, boolean join) {
                        heard.add("loaded " + key.scope());
                    }

                    @Override
                    public void forget(ProfileKey key) {
                        heard.add("forget " + key.scope());
                    }
                })
                .build();
        profiles.start();
        settle();
    }

    private void settle() throws Exception {
        for (int quiet = 0; quiet < 12; ) {
            skyblock.settle();
            db.submit("wait", () -> null).get();
            quiet = main.drain() ? 0 : quiet + 1;
        }
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    private SackScopes scopes(String setting) {
        ScopeResolver resolver = new ScopeResolver(setting, null, null, false);
        return new SackScopes(profiles, () -> resolver);
    }

    private void put(UUID owner, String scope, String item, long qty) throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, scope, item, qty)));
    }

    @Test
    void withoutRoyalSkyblockEachPlayerHasOneSet() throws Exception {
        put(ann, ScopeResolver.GLOBAL, "wheat", 5);
        start(Skyblock.State.ABSENT);
        skyblock.joinWithoutProfile(ann);
        assertEquals(new SackKey(ann, ScopeResolver.GLOBAL), scopes("%royalskyblock_profile_id%").keyFor(player(ann)));
        assertEquals(new SackKey(ann, ScopeResolver.GLOBAL), scopes("").keyFor(player(ann)));
        assertEquals(5L, storage.load(ann, ScopeResolver.GLOBAL).contents().get("wheat"));
        assertTrue(!scopes("").byProfileId());
    }

    @Test
    void withRoyalSkyblockTheActiveProfileIsUsedWhateverTheSetting() throws Exception {
        start(Skyblock.State.RUNNING);
        UUID solo = skyblock.create(ann, "solo");
        UUID iron = skyblock.create(ann, "ironman");
        skyblock.join(ann, solo);
        settle();
        for (String setting : new String[] {"%royalskyblock_profile_id%", "", "%player_name%"}) {
            assertEquals(new SackKey(ann, solo.toString()), scopes(setting).keyFor(player(ann)), setting);
        }
        skyblock.switchTo(ann, iron);
        settle();
        assertEquals(new SackKey(ann, iron.toString()), scopes("").keyFor(player(ann)));
        assertTrue(scopes("").byProfileId());
    }

    @Test
    void whileTheProfileLoadsThereAreNoSacks() throws Exception {
        start(Skyblock.State.RUNNING);
        skyblock.startJoining(ann);
        SackScopes scopes = scopes("");
        assertNull(scopes.keyFor(player(ann)));
        assertEquals("no-profile", scopes.whyNot(player(ann)));
    }

    @Test
    void royalSkyblockInstalledButOffClosesTheSacks() throws Exception {
        start(Skyblock.State.OFF);
        SackScopes scopes = scopes("");
        assertNull(scopes.keyFor(player(ann)));
        assertEquals("sacks-closed", scopes.whyNot(player(ann)));
    }

    @Test
    void oldSacksGoToTheOldestOwnProfileThatIsNotIronman() throws Exception {
        put(ann, ScopeResolver.GLOBAL, "wheat", 40);
        storage.upgrade(ann, ScopeResolver.GLOBAL, "farming", 0, 2);
        start(Skyblock.State.RUNNING);
        UUID iron = skyblock.create(ann, "ironman");
        UUID solo = skyblock.create(ann, "solo");
        skyblock.join(ann, iron);
        settle();
        assertTrue(storage.load(ann, iron.toString()).contents().isEmpty(), "never onto Ironman");
        assertEquals(Map.of("wheat", 40L), storage.load(ann, solo.toString()).contents());
        assertEquals(2, storage.load(ann, solo.toString()).tiers().get("farming"));
        assertTrue(storage.load(ann, ScopeResolver.GLOBAL).contents().isEmpty(), "moved, not copied");
    }

    @Test
    void aKickedMembersSacksFollowThemWithTheHigherSize() throws Exception {
        start(Skyblock.State.RUNNING);
        UUID coop = skyblock.create(bob, "coop");
        UUID own = skyblock.create(ann, "solo");
        skyblock.addMember(coop, ann);
        skyblock.join(ann, coop);
        settle();
        put(ann, coop.toString(), "wheat", 30);
        storage.upgrade(ann, coop.toString(), "farming", 0, 3);
        put(ann, own.toString(), "wheat", 5);
        storage.upgrade(ann, own.toString(), "farming", 0, 1);
        skyblock.kick(coop, ann, own);
        settle();
        assertEquals(Map.of("wheat", 35L), storage.load(ann, own.toString()).contents());
        assertEquals(3, storage.load(ann, own.toString()).tiers().get("farming"));
        assertTrue(storage.load(ann, coop.toString()).contents().isEmpty());
        assertTrue(heard.contains("forget " + coop), heard.toString());
    }

    @Test
    void aClaimerGetsTheContentsButNotTheSizes() throws Exception {
        start(Skyblock.State.RUNNING);
        UUID coop = skyblock.create(bob, "coop");
        skyblock.addMember(coop, ann);
        skyblock.join(bob, coop);
        settle();
        put(ann, coop.toString(), "wheat", 30);
        storage.upgrade(ann, coop.toString(), "farming", 0, 3);
        skyblock.removeMember(coop, ann, true);
        skyblock.claim(coop, ann, bob);
        settle();
        assertEquals(Map.of("wheat", 30L), storage.load(bob, coop.toString()).contents());
        assertTrue(storage.load(bob, coop.toString()).tiers().isEmpty());
        assertTrue(storage.load(ann, coop.toString()).tiers().isEmpty(), "the former member's sizes go");
    }

    @Test
    void coinsOwedMoveAlongAndAreTakenOnce() throws Exception {
        storage.addOwed(ann, "coop", 250);
        storage.addOwed(ann, "coop", 50);
        storage.move(ann, "coop", ann, "solo", true);
        assertEquals(300.0, storage.takeOwed(ann, "solo"));
        assertEquals(0.0, storage.takeOwed(ann, "solo"));
        assertEquals(0.0, storage.takeOwed(ann, "coop"));
    }

    @Test
    void anotherProfilePluginsScopesDontCountAsRoyalSkyblockData() throws Exception {
        SackRows rows = new SackRows(storage, ScopeResolver.GLOBAL);
        put(ann, ScopeResolver.GLOBAL, "wheat", 1);
        put(ann, "Ann", "wheat", 1);
        org.junit.jupiter.api.Assertions.assertFalse(storage.tx().<Boolean>inTransaction(tx -> rows.anyProfileRows(tx.connection())));
        put(ann, UUID.randomUUID().toString(), "wheat", 1);
        assertTrue(storage.tx().<Boolean>inTransaction(tx -> rows.anyProfileRows(tx.connection())));
    }
}
