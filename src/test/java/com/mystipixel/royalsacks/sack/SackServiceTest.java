package com.mystipixel.royalsacks.sack;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.MainThread;
import com.mystipixel.royalsacks.hooks.EconGuardHook;
import com.mystipixel.royalsacks.hooks.SkyblockSave;
import com.mystipixel.royalsacks.hooks.VaultHook;
import com.mystipixel.royalsacks.item.ItemMatcher;
import com.mystipixel.royalsacks.message.MessageManager;
import com.mystipixel.royalsacks.scope.ScopeResolver;
import com.mystipixel.royalsacks.storage.SackStorage;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SackServiceTest {

    private final SackDefinition farming = new SackDefinition("agronomy", "Agronomy", "wheat", List.of("wheat"),
            List.of(new SackDefinition.Tier("Small", 10_000, 0, List.of())));
    private SackStorage storage;
    private SackRegistry registry;
    private ItemMatcher matcher;
    private final VaultHook vault = mock(VaultHook.class);
    private final EconGuardHook econGuard = mock(EconGuardHook.class);
    private SackService service;
    private MockedStatic<Bukkit> bukkit;
    private final List<List<SackStorage.Delta>> applied = new ArrayList<>();
    private final SkyblockSave skyblock = mock(SkyblockSave.class);
    // when set, the upgrade's database task answers with this future instead of running
    private CompletableFuture<Object> upgradeAnswer;

    private MessageManager messages;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        bukkit = mockStatic(Bukkit.class);
        db = mock(DbExecutor.class);
        // the database thread runs at once, and its answers arrive on the "main thread" at once
        when(db.mainThread()).thenReturn(MainThread.direct());
        when(db.submit(anyString(), any(Callable.class))).thenAnswer(call -> {
            if (upgradeAnswer != null && ((String) call.getArgument(0)).startsWith("upgrade ")) {
                return upgradeAnswer;
            }
            try {
                return CompletableFuture.completedFuture(((Callable<Object>) call.getArgument(1)).call());
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            }
        });
        storage = mock(SackStorage.class);
        doAnswer(call -> {
            applied.add(List.copyOf(call.getArgument(0)));
            return null;
        }).when(storage).apply(any());
        ScopeResolver scopes = mock(ScopeResolver.class);
        when(scopes.scopeFor(any())).thenReturn(ScopeResolver.GLOBAL);
        registry = mock(SackRegistry.class);
        when(registry.sackOf("wheat")).thenReturn(farming);
        when(registry.all()).thenReturn(List.of(farming));
        matcher = mock(ItemMatcher.class);
        messages = mock(MessageManager.class);
        service = new SackService(db, storage, messages, vault, econGuard,
                skyblock, Logger.getAnonymousLogger(), () -> scopes);
        service.configure(registry, matcher, new SackService.Settings(true, false, 60_000));
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    private Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("P" + id.toString().substring(0, 4));
        when(player.isConnected()).thenReturn(true);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[36]);
        when(inventory.addItem(any(ItemStack[].class))).thenReturn(new HashMap<>());
        when(player.getInventory()).thenReturn(inventory);
        return player;
    }

    private DbExecutor db;

    private Player loaded(long wheat) throws SQLException {
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("wheat", wheat), Map.of()));
        service.load(new SackKey(id, ScopeResolver.GLOBAL));
        return player;
    }

    private ItemStack wheatStacks() {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.getAmount()).thenReturn(64);
        when(matcher.create("wheat", 1)).thenReturn(stack);
        when(matcher.create(any(String.class), org.mockito.ArgumentMatchers.intThat(n -> n > 1))).thenReturn(stack);
        when(matcher.displayName("wheat")).thenReturn("Wheat");
        return stack;
    }

    @Test
    void aBadRowNoLongerHoldsBackOtherPlayersWrites() throws Exception {
        Player good = loaded(0);
        Player bad = loaded(0);
        doAnswer(call -> {
            List<SackStorage.Delta> deltas = call.getArgument(0);
            if (deltas.stream().anyMatch(d -> d.owner().equals(bad.getUniqueId()))) {
                throw new java.sql.SQLDataException("BIGINT value is out of range", "22003");
            }
            applied.add(List.copyOf(deltas));
            return null;
        }).when(storage).apply(any());
        service.give(good, "wheat", 10);
        service.give(bad, "wheat", 10);

        service.flush();

        assertEquals(1, applied.size(), "the good player's change is written on its own");
        assertEquals(good.getUniqueId(), applied.get(0).get(0).owner());
        assertEquals(1, applied.get(0).size());
    }

    @Test
    void aWithdrawalThatFinishesAfterARelogGoesToTheNewPlayerObject() throws Exception {
        Player before = loaded(500);
        wheatStacks();
        when(storage.withdraw(before.getUniqueId(), ScopeResolver.GLOBAL, "wheat", 64)).thenAnswer(call -> {
            // the player relogs while the database works
            Player after = player(before.getUniqueId());
            bukkit.when(() -> Bukkit.getPlayer(before.getUniqueId())).thenReturn(after);
            return true;
        });

        service.withdraw(before, "wheat", SackService.Withdraw.STACK, () -> { });

        verify(before.getInventory(), never()).addItem(any(ItemStack[].class));
        Player after = Bukkit.getPlayer(before.getUniqueId());
        verify(after.getInventory()).addItem(any(ItemStack[].class));
        assertEquals(436, service.state(new SackKey(before.getUniqueId(), ScopeResolver.GLOBAL)).amount("wheat"));
    }

    @Test
    void aWithdrawalThatFinishesAfterTheyLeftGoesBackIntoTheSack() throws Exception {
        Player player = loaded(500);
        wheatStacks();
        when(storage.withdraw(player.getUniqueId(), ScopeResolver.GLOBAL, "wheat", 64)).thenAnswer(call -> {
            bukkit.when(() -> Bukkit.getPlayer(player.getUniqueId())).thenReturn(null);
            return true;
        });

        service.withdraw(player, "wheat", SackService.Withdraw.STACK, () -> { });
        service.flush();

        verify(player.getInventory(), never()).addItem(any(ItemStack[].class));
        assertTrue(applied.stream().flatMap(List::stream).anyMatch(d -> d.itemId().equals("wheat") && d.qty() == 64),
                "the 64 the database took out are written back");
    }

    @Test
    void aWithdrawalThatFinishesAfterTheyDiedGoesBackIntoTheSack() throws Exception {
        Player player = loaded(500);
        wheatStacks();
        when(storage.withdraw(player.getUniqueId(), ScopeResolver.GLOBAL, "wheat", 64)).thenAnswer(call -> {
            when(player.isDead()).thenReturn(true);
            return true;
        });

        service.withdraw(player, "wheat", SackService.Withdraw.STACK, () -> { });

        verify(player.getInventory(), never()).addItem(any(ItemStack[].class));
        assertEquals(500, service.state(new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL)).amount("wheat"));
    }

    @Test
    void anOutageIsNotRetriedPlayerByPlayer() throws Exception {
        Player one = loaded(0);
        Player two = loaded(0);
        List<Integer> sizes = new ArrayList<>();
        doAnswer(call -> {
            sizes.add(((List<?>) call.getArgument(0)).size());
            throw new SQLException("Communications link failure", "08S01");
        }).when(storage).apply(any());
        service.give(one, "wheat", 10);
        service.give(two, "wheat", 10);

        service.flush();

        assertEquals(List.of(2), sizes, "one attempt for the batch, kept for the next flush");
    }

    @Test
    void dataErrorsAreToldApartFromConnectionErrors() {
        assertTrue(SackService.dataError(new RuntimeException(new java.sql.SQLDataException("out of range"))));
        assertTrue(SackService.dataError(new SQLException("dup", "23000")));
        org.junit.jupiter.api.Assertions.assertFalse(SackService.dataError(new SQLException("gone", "08S01")));
        org.junit.jupiter.api.Assertions.assertFalse(SackService.dataError(new IllegalStateException()));
    }

    @Test
    void anUpgradeRefundForADeadPlayerWaitsForTheRespawn() throws Exception {
        SackDefinition paid = new SackDefinition("mining", "Mining", "cobblestone", List.of("cobblestone"),
                List.of(new SackDefinition.Tier("Small", 100, 0, List.of(new SackDefinition.ItemCost("diamond", 2)))));
        when(registry.get("mining")).thenReturn(paid);
        Player player = loaded(0);
        ItemStack diamonds = mock(ItemStack.class);
        when(matcher.count(player, "diamond")).thenReturn(2);
        when(matcher.take(player, "diamond", 2)).thenReturn(List.of(diamonds));
        when(storage.upgrade(org.mockito.ArgumentMatchers.eq(player.getUniqueId()), org.mockito.ArgumentMatchers.eq(ScopeResolver.GLOBAL), org.mockito.ArgumentMatchers.eq("mining"), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(1), any())).thenAnswer(call -> {
            when(player.isDead()).thenReturn(true);
            return false;
        });

        service.upgrade(player, "mining", () -> { });
        verify(player.getInventory(), never()).addItem(any(ItemStack[].class));

        when(player.isDead()).thenReturn(false);
        service.respawned(player);
        verify(player.getInventory()).addItem(any(ItemStack[].class));
    }

    private Player buying(boolean saved, boolean refundWorks) throws Exception {
        when(registry.get("mining")).thenReturn(new SackDefinition("mining", "Mining", "cobblestone",
                List.of("cobblestone"), List.of(new SackDefinition.Tier("Small", 100, 500, List.of()))));
        Player player = loaded(0);
        Economy economy = mock(Economy.class);
        when(vault.isReady()).thenReturn(true);
        when(vault.has(player, 500)).thenReturn(true);
        when(vault.take(player, 500)).thenReturn(economy);
        when(vault.refund(economy, player, 500)).thenReturn(refundWorks);
        when(storage.upgrade(org.mockito.ArgumentMatchers.eq(player.getUniqueId()), org.mockito.ArgumentMatchers.eq(ScopeResolver.GLOBAL), org.mockito.ArgumentMatchers.eq("mining"), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(1), any())).thenReturn(saved);
        service.upgrade(player, "mining", () -> { });
        return player;
    }

    @Test
    void aBoughtSizeIsReportedOnce() throws Exception {
        Player player = buying(true, true);
        verify(econGuard).upgradePaid(player, null, "mining", 500);
        verifyNoMoreInteractions(econGuard);
    }

    @Test
    void aFailedUpgradeIsReportedAsPaidAndGivenBack() throws Exception {
        Player player = buying(false, true);
        verify(econGuard).upgradePaid(player, null, "mining", 500);
        verify(econGuard).upgradeRefunded(player, null, "mining", 500);
    }

    @Test
    void aRefundTheEconomyRefusedIsNotReported() throws Exception {
        Player player = buying(false, false);
        verify(econGuard).upgradePaid(player, null, "mining", 500);
        verifyNoMoreInteractions(econGuard);
    }

    @Test
    void aBoughtSizeOnAProfileIsReportedWithThatProfile() throws Exception {
        String profile = UUID.randomUUID().toString();
        service = new SackService(db, storage, messages, vault, econGuard, skyblock, Logger.getAnonymousLogger(),
                new Scopes() {
                    @Override
                    public SackKey keyFor(Player player) {
                        return new SackKey(player.getUniqueId(), profile);
                    }

                    @Override
                    public boolean byProfileId() {
                        return true;
                    }
                });
        service.configure(registry, matcher, new SackService.Settings(true, false, 60_000));
        when(registry.get("mining")).thenReturn(new SackDefinition("mining", "Mining", "cobblestone",
                List.of("cobblestone"), List.of(new SackDefinition.Tier("Small", 100, 500, List.of()))));
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, profile)).thenReturn(new SackStorage.Snapshot(Map.of(), Map.of()));
        service.load(new SackKey(id, profile));
        Economy economy = mock(Economy.class);
        when(vault.isReady()).thenReturn(true);
        when(vault.has(player, 500)).thenReturn(true);
        when(vault.take(player, 500)).thenReturn(economy);
        when(vault.refund(economy, player, 500)).thenReturn(true);
        when(storage.upgrade(org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.eq(profile),
                org.mockito.ArgumentMatchers.eq("mining"), org.mockito.ArgumentMatchers.eq(0),
                org.mockito.ArgumentMatchers.eq(1), any())).thenReturn(false);

        service.upgrade(player, "mining", () -> { });

        verify(econGuard).upgradePaid(player, profile, "mining", 500);
        verify(econGuard).upgradeRefunded(player, profile, "mining", 500);
    }

    @Test
    void aLoadedProfileIsReadAgainAndItsOwedCoinsArePaid() throws Exception {
        Player player = loaded(5);
        SackKey key = new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL);
        when(storage.load(key.owner(), key.scope())).thenReturn(new SackStorage.Snapshot(Map.of("wheat", 9L), Map.of()));
        when(storage.takeOwed(key.owner(), key.scope())).thenReturn(250.0);
        when(vault.isReady()).thenReturn(true);
        when(vault.deposit(player, 250.0)).thenReturn(true);

        service.profileLoaded(key);

        assertEquals(9L, service.state(key).amount("wheat"), "read again although it was in memory");
        verify(vault).deposit(player, 250.0);
    }

    @Test
    void forgetWritesWhatIsPendingAndDropsTheCopy() throws Exception {
        Player player = loaded(5);
        SackKey key = new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL);
        service.give(player, "wheat", 3);
        service.forget(key);
        assertEquals(List.of(new SackStorage.Delta(key.owner(), key.scope(), "wheat", 3)), applied.get(applied.size() - 1));
        org.junit.jupiter.api.Assertions.assertNull(service.state(key));
    }

    @Test
    void insertMovesWhatFitsAndSavesThePlayer() throws Exception {
        Player player = loaded(9_990);
        ItemStack wheat = mock(ItemStack.class);
        when(wheat.getAmount()).thenReturn(20);
        when(matcher.idOf(wheat)).thenReturn("wheat");
        ItemStack[] contents = new ItemStack[36];
        contents[3] = wheat;
        when(player.getInventory().getStorageContents()).thenReturn(contents);

        service.insert(player, null, () -> { });

        verify(wheat).setAmount(10);
        verify(player.getInventory()).setStorageContents(contents);
        assertEquals(10_000, service.state(new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL)).amount("wheat"));
        assertEquals(1, applied.size(), "written at once, not at the next flush");
    }

    @Test
    void aSaleTakesFromTheDatabaseAndAFailedOneGivesBack() throws Exception {
        Player player = loaded(500);
        wheatStacks();
        com.mystipixel.royalsacks.hooks.BazaarHook bazaar = mock(com.mystipixel.royalsacks.hooks.BazaarHook.class);
        when(bazaar.available()).thenReturn(true);
        when(bazaar.idOf(any())).thenReturn("minecraft:wheat");
        when(storage.withdraw(player.getUniqueId(), ScopeResolver.GLOBAL, "wheat", 300)).thenReturn(true);
        List<Map<String, Long>> asked = new ArrayList<>();
        when(bazaar.sellAll(any(), any(), any(), any())).thenAnswer(call -> {
            asked.add(Map.copyOf(call.getArgument(1)));
            java.util.function.BiFunction<String, Long, CompletableFuture<Boolean>> take = call.getArgument(2);
            java.util.function.BiConsumer<String, Long> giveBack = call.getArgument(3);
            assertTrue(take.apply("minecraft:wheat", 300L).join());
            // the payment failed after the take
            giveBack.accept("minecraft:wheat", 300L);
            return CompletableFuture.completedFuture(new com.mystipixel.royalsacks.hooks.BazaarHook.Sold(0, 0, 0, "", List.of()));
        });

        service.sell(player, null, bazaar, () -> { });

        assertEquals(List.of(Map.of("minecraft:wheat", 500L)), asked);
        SackKey key = new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL);
        assertEquals(500, service.state(key).amount("wheat"), "taken, then given back");
        assertTrue(!service.busy(player.getUniqueId()));
    }

    private Player stuckUpgrade(CompletableFuture<Object> answer, int tierInDatabase) throws Exception {
        upgradeAnswer = answer;
        service.stuckWait = java.time.Duration.ofMillis(50);
        Player player = buying(true, true);
        when(storage.load(player.getUniqueId(), ScopeResolver.GLOBAL)).thenReturn(
                new SackStorage.Snapshot(Map.of(), Map.of("mining", tierInDatabase)));
        service.shutdown(java.time.Duration.ofMillis(10));
        return player;
    }

    @Test
    void anUpgradeStillRunningAtShutdownThatWasSavedIsNotRefunded() throws Exception {
        Player player = stuckUpgrade(new CompletableFuture<>(), 1);
        verify(vault, never()).refund(any(), any(), org.mockito.ArgumentMatchers.anyDouble());
        verify(econGuard, never()).upgradeRefunded(any(), any(), any(), org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void anUpgradeStillRunningAtShutdownThatCantBeToldIsNotRefunded() throws Exception {
        stuckUpgrade(new CompletableFuture<>(), 0);
        verify(vault, never()).refund(any(), any(), org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void anUpgradeThatNeverRanBeforeShutdownIsRefunded() throws Exception {
        CompletableFuture<Object> cancelled = new CompletableFuture<>();
        cancelled.completeExceptionally(new java.util.concurrent.CancellationException("shut down before this ran"));
        Player player = stuckUpgrade(cancelled, 0);
        verify(econGuard).upgradeRefunded(player, null, "mining", 500);
    }

    // fails while shutdown() waits for it, as an interrupted write does
    private CompletableFuture<Object> failsDuringTheWait() {
        CompletableFuture<Object> f = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                .execute(() -> f.completeExceptionally(new SQLException("interrupted")));
        return f;
    }

    @Test
    void anUpgradeThatFailedAtShutdownIsRefundedOnlyWhenTheDatabaseShowsTheOldSize() throws Exception {
        service.stuckWait = java.time.Duration.ofSeconds(2);
        Player player = stuckUpgradeWaiting(failsDuringTheWait(), 0);
        verify(econGuard).upgradeRefunded(player, null, "mining", 500);

        setUpAgain();
        Player saved = stuckUpgradeWaiting(failsDuringTheWait(), 1);
        verify(econGuard, never()).upgradeRefunded(saved, null, "mining", 500);
    }

    private Player stuckUpgradeWaiting(CompletableFuture<Object> answer, int tierInDatabase) throws Exception {
        upgradeAnswer = answer;
        service.stuckWait = java.time.Duration.ofSeconds(2);
        Player player = buying(true, true);
        when(storage.load(player.getUniqueId(), ScopeResolver.GLOBAL)).thenReturn(
                new SackStorage.Snapshot(Map.of(), Map.of("mining", tierInDatabase)));
        service.shutdown(java.time.Duration.ofMillis(10));
        return player;
    }

    @Test
    void anUpgradeThatFinishesWhileTheDatabaseIsReadIsNotRefunded() throws Exception {
        CompletableFuture<Object> running = new CompletableFuture<>();
        upgradeAnswer = running;
        service.stuckWait = java.time.Duration.ofMillis(50);
        Player player = buying(true, true);
        // the read still sees the old size, and the write commits right after it
        when(storage.load(player.getUniqueId(), ScopeResolver.GLOBAL)).thenAnswer(call -> {
            running.complete(true);
            return new SackStorage.Snapshot(Map.of(), Map.of("mining", 0));
        });
        service.shutdown(java.time.Duration.ofMillis(10));
        verify(econGuard, never()).upgradeRefunded(any(), any(), any(), org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void aSizeThatIsNeitherOldNorNewIsNotRefunded() throws Exception {
        Player player = stuckUpgradeWaiting(failsDuringTheWait(), 3);
        verify(econGuard, never()).upgradeRefunded(player, null, "mining", 500);
    }

    private void setUpAgain() throws Exception {
        tearDown();
        org.mockito.Mockito.reset(vault, econGuard, skyblock);
        upgradeAnswer = null;
        setUp();
    }

    @Test
    void aPlayerWhoseOwnDropASackTookIsSavedAfterTheFlush() throws Exception {
        Player player = loaded(0);
        service.give(player, "wheat", 10);
        service.saveAfterFlush(player);
        verify(skyblock, never()).save(player.getUniqueId());

        service.flush();
        verify(skyblock).save(player.getUniqueId());

        service.flush();
        verify(skyblock).save(player.getUniqueId());
    }

    @Test
    void aFailedFlushKeepsTheSaveForTheNextOne() throws Exception {
        Player player = loaded(0);
        doThrow(new SQLException("down")).doAnswer(call -> null).when(storage).apply(any());
        service.give(player, "wheat", 10);
        service.saveAfterFlush(player);

        service.flush();
        verify(skyblock, never()).save(player.getUniqueId());

        service.flush();
        verify(skyblock).save(player.getUniqueId());
    }

    @Test
    void anUpgradeTakesWhatTheInventoryLacksFromTheSack() throws Exception {
        SackDefinition mining = new SackDefinition("mining", "Mining", "diamond", List.of("diamond"),
                List.of(new SackDefinition.Tier("Small", 100, 0, List.of(new SackDefinition.ItemCost("diamond", 3)))));
        when(registry.get("mining")).thenReturn(mining);
        when(registry.sackOf("diamond")).thenReturn(mining);
        service.configure(registry, matcher, new SackService.Settings(true, false, 60_000, true));
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("diamond", 5L), Map.of()));
        service.load(new SackKey(id, ScopeResolver.GLOBAL));
        when(matcher.count(player, "diamond")).thenReturn(1);
        when(matcher.take(player, "diamond", 1)).thenReturn(List.of(mock(ItemStack.class)));
        when(storage.upgrade(id, ScopeResolver.GLOBAL, "mining", 0, 1, Map.of("diamond", 2L))).thenReturn(true);

        service.upgrade(player, "mining", () -> { });

        verify(storage).upgrade(id, ScopeResolver.GLOBAL, "mining", 0, 1, Map.of("diamond", 2L));
        assertEquals(3L, service.state(new SackKey(id, ScopeResolver.GLOBAL)).amount("diamond"));
        assertEquals(1, service.state(new SackKey(id, ScopeResolver.GLOBAL)).storedTier("mining"));
        verify(messages).send(org.mockito.ArgumentMatchers.eq(player), org.mockito.ArgumentMatchers.eq("upgrade-from-sack"),
                any());
        verify(skyblock).save(id);
    }

    @Test
    void withoutTheSettingTheSackDoesNotPay() throws Exception {
        SackDefinition mining = new SackDefinition("mining", "Mining", "diamond", List.of("diamond"),
                List.of(new SackDefinition.Tier("Small", 100, 0, List.of(new SackDefinition.ItemCost("diamond", 3)))));
        when(registry.get("mining")).thenReturn(mining);
        when(registry.sackOf("diamond")).thenReturn(mining);
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("diamond", 5L), Map.of()));
        service.load(new SackKey(id, ScopeResolver.GLOBAL));
        when(matcher.count(player, "diamond")).thenReturn(1);
        when(matcher.displayName("diamond")).thenReturn("Diamond");

        service.upgrade(player, "mining", () -> { });

        verify(storage, never()).upgrade(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(matcher, never()).take(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void pickupCanBeTurnedOffPerSackAndPerItem() throws Exception {
        Player player = loaded(0);
        assertEquals(5, service.pickup(player, "wheat", 5));
        service.setSackPickup(player, "agronomy", false);
        assertEquals(0, service.pickup(player, "wheat", 5));
        service.setSackPickup(player, "agronomy", true);
        service.setItemPickup(player, "wheat", false);
        assertEquals(0, service.pickup(player, "wheat", 5));
        org.junit.jupiter.api.Assertions.assertFalse(service.canTake(player, "wheat"));
        service.setItemPickup(player, "wheat", true);
        assertEquals(5, service.pickup(player, "wheat", 5));
    }

    @Test
    void fullSetsAreCompactedAsTheyComeIn() throws Exception {
        SackDefinition mining = new SackDefinition("mining", "Mining", "cobblestone", List.of("cobblestone", "ench"),
                List.of(new SackDefinition.Tier("Small", 200, 0, List.of())), null,
                Map.of("cobblestone", new SackDefinition.Compact("ench", 160)));
        when(registry.sackOf("cobblestone")).thenReturn(mining);
        when(registry.sackOf("ench")).thenReturn(mining);
        when(registry.compactOf("cobblestone")).thenReturn(new SackDefinition.Compact("ench", 160));
        when(matcher.known("ench")).thenReturn(true);
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("cobblestone", 150L), Map.of()));
        when(storage.convert(any(), any(), any())).thenReturn(true);
        SackKey key = new SackKey(id, ScopeResolver.GLOBAL);
        service.load(key);

        // 50 fit before the cap of 200; compacting at 160 frees room, so all 64 go in
        assertEquals(64, service.pickup(player, "cobblestone", 64));
        assertEquals(54L, service.state(key).amount("cobblestone"));
        assertEquals(1L, service.state(key).amount("ench"));

        service.flush();
        long cobble = applied.stream().flatMap(List::stream).filter(d -> d.itemId().equals("cobblestone"))
                .mapToLong(SackStorage.Delta::qty).sum();
        long ench = applied.stream().flatMap(List::stream).filter(d -> d.itemId().equals("ench"))
                .mapToLong(SackStorage.Delta::qty).sum();
        assertEquals(64, cobble, "pickups go in as usual");
        assertEquals(0, ench);
        verify(storage).convert(id, ScopeResolver.GLOBAL,
                List.of(new SackStorage.Conversion("cobblestone", 160, "ench", 1)));

        service.setCompact(player, "cobblestone", false);
        assertEquals(64, service.pickup(player, "cobblestone", 64));
        assertEquals(118L, service.state(key).amount("cobblestone"), "turned off: no compacting");
    }

    @Test
    void aCompactionTheDatabaseRefusesIsUndone() throws Exception {
        // e.g. a withdrawal still on its way took some of the cobblestone the state still counts
        SackDefinition mining = new SackDefinition("mining", "Mining", "cobblestone", List.of("cobblestone", "ench"),
                List.of(new SackDefinition.Tier("Small", 200, 0, List.of())), null,
                Map.of("cobblestone", new SackDefinition.Compact("ench", 160)));
        when(registry.sackOf("cobblestone")).thenReturn(mining);
        when(registry.sackOf("ench")).thenReturn(mining);
        when(registry.compactOf("cobblestone")).thenReturn(new SackDefinition.Compact("ench", 160));
        when(matcher.known("ench")).thenReturn(true);
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("cobblestone", 150L), Map.of()));
        when(storage.convert(any(), any(), any())).thenReturn(false);
        SackKey key = new SackKey(id, ScopeResolver.GLOBAL);
        service.load(key);
        // what the database really holds by then: 64 of the 200 went out with the withdrawal
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("cobblestone", 136L), Map.of()));

        assertEquals(50, service.pickup(player, "cobblestone", 64), "no room was freed after all");
        assertEquals(136L, service.state(key).amount("cobblestone"), "read again after the refusal");
        assertEquals(0L, service.state(key).amount("ench"));
    }

    @Test
    void anUpgradeShortOfItemsCountsTheSackInWhatItSays() throws Exception {
        service.configure(registry, matcher, new SackService.Settings(true, false, 60_000, true));
        SackDefinition farming = new SackDefinition("farming", "Farming", "wheat", List.of("wheat"),
                List.of(new SackDefinition.Tier("Small", 100, 0, List.of()),
                        new SackDefinition.Tier("Medium", 200, 0, List.of(new SackDefinition.ItemCost("wheat", 50)))),
                null);
        when(registry.get("farming")).thenReturn(farming);
        when(registry.sackOf("wheat")).thenReturn(farming);
        UUID id = UUID.randomUUID();
        Player player = player(id);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        when(storage.load(id, ScopeResolver.GLOBAL)).thenReturn(new SackStorage.Snapshot(Map.of("wheat", 30L), Map.of()));
        SackKey key = new SackKey(id, ScopeResolver.GLOBAL);
        service.load(key);
        when(matcher.count(player, "wheat")).thenReturn(10);
        when(matcher.displayName("wheat")).thenReturn("Wheat");
        service.upgrade(player, "farming", () -> { });
        verify(messages).send(player, "need-items-sack", Map.of("amount", "50", "item", "Wheat", "have", "40"));
    }

    @Test
    void knownScopesAreTheStoredOnesAndGlobalWhenNotPerProfile() throws Exception {
        UUID id = UUID.randomUUID();
        when(storage.scopesOf(id)).thenReturn(List.of("profile-1"));
        java.util.SortedSet<String> known = service.knownScopes(id).get();
        assertEquals(java.util.Set.of("profile-1", ScopeResolver.GLOBAL), known);
        org.junit.jupiter.api.Assertions.assertFalse(known.contains("profle-1"), "a typo isn't a profile");
    }

    @Test
    void anOfflinePlayersSacksCanBeGivenTakenAndReset() throws Exception {
        SackKey key = new SackKey(UUID.randomUUID(), "profile-1");
        org.junit.jupiter.api.Assertions.assertTrue(service.give(key, "wheat", 7, "Admin"));
        service.flush();
        assertEquals(List.of(new SackStorage.Delta(key.owner(), "profile-1", "wheat", 7)), applied.get(0));

        when(storage.withdraw(key.owner(), "profile-1", "wheat", 3)).thenReturn(true);
        List<Boolean> took = new ArrayList<>();
        service.take(key, "wheat", 3, "Admin", took::add);
        assertEquals(List.of(true), took);

        when(storage.clear(key.owner(), "profile-1", List.of("wheat"))).thenReturn(Map.of("wheat", 4L));
        List<Long> removed = new ArrayList<>();
        service.reset(key, List.of("wheat"), "Admin", removed::add);
        assertEquals(List.of(4L), removed);
        verify(storage).log(key.owner(), "profile-1", "Admin", "admin-reset", "wheat", 4);
    }

    @Test
    void aResetOfAnOnlinePlayerKeepsWhatCameInMeanwhile() throws Exception {
        Player player = loaded(10);
        SackKey key = new SackKey(player.getUniqueId(), ScopeResolver.GLOBAL);
        when(storage.clear(any(), any(), any())).thenReturn(Map.of("wheat", 10L));
        service.reset(key, List.of("wheat"), "Admin", n -> { });
        assertEquals(0L, service.state(key).amount("wheat"));
        assertEquals(5, service.pickup(player, "wheat", 5));
        assertEquals(5L, service.state(key).amount("wheat"));
    }
}
