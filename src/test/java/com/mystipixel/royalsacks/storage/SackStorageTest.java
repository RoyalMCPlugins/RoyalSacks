package com.mystipixel.royalsacks.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SackStorageTest {

    @TempDir
    Path dir;

    private SackStorage storage;
    private final UUID owner = UUID.randomUUID();

    @BeforeEach
    void open() throws Exception {
        storage = SackStorage.sqlite(new File(dir.toFile(), "sacks.db"));
    }

    @AfterEach
    void close() {
        storage.close();
    }

    @Test
    void mariadbIsMysqlAndAnUnknownTypeIsNamed() {
        List<String> logged = new ArrayList<>();
        Logger logger = Logger.getLogger("storage-type-test");
        logger.setUseParentHandlers(false);
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                logged.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            File missing = new File(dir.toFile(), "missing.db");
            assertTrue(SackStorage.usesMysql("mysql", missing, logger));
            assertTrue(SackStorage.usesMysql(" MariaDB ", missing, logger));
            assertFalse(SackStorage.usesMysql("sqlite", missing, logger));
            assertEquals(List.of(), logged);

            // a server that ran on the file by mistake is told where its sacks are
            assertTrue(SackStorage.usesMysql("MARIADB", new File(dir.toFile(), "sacks.db"), logger));
            assertTrue(logged.getFirst().contains("sacks.db"), logged.toString());
            assertFalse(SackStorage.usesMysql("postgres", missing, logger));
            assertTrue(logged.getLast().contains("'postgres'"), logged.toString());
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void depositsAddUpPerScope() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "p1", "wheat", 10),
                new SackStorage.Delta(owner, "p1", "carrot", 3),
                new SackStorage.Delta(owner, "p2", "wheat", 1)));
        storage.apply(List.of(new SackStorage.Delta(owner, "p1", "wheat", 5)));
        assertEquals(15L, storage.load(owner, "p1").contents().get("wheat"));
        assertEquals(3L, storage.load(owner, "p1").contents().get("carrot"));
        assertEquals(1L, storage.load(owner, "p2").contents().get("wheat"));
        assertTrue(storage.load(UUID.randomUUID(), "p1").contents().isEmpty());
    }

    @Test
    void aWithdrawalNeverTakesMoreThanIsStored() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "wheat", 10)));
        assertFalse(storage.withdraw(owner, "s", "wheat", 11));
        assertTrue(storage.withdraw(owner, "s", "wheat", 10));
        assertFalse(storage.withdraw(owner, "s", "wheat", 1));
        assertFalse(storage.withdraw(owner, "s", "carrot", 1));
        assertTrue(storage.load(owner, "s").contents().isEmpty(), "empty rows are not loaded");
    }

    @Test
    void twoServersCannotSpendTheSameItems() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "wheat", 100)));
        SackStorage other = SackStorage.sqlite(new File(dir.toFile(), "sacks.db"));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Boolean>> tries = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                SackStorage which = i % 2 == 0 ? storage : other;
                tries.add(() -> which.withdraw(owner, "s", "wheat", 7));
            }
            int succeeded = 0;
            for (Future<Boolean> f : pool.invokeAll(tries)) {
                if (f.get()) {
                    succeeded++;
                }
            }
            assertEquals(14, succeeded, "100 / 7 = 14 withdrawals fit");
            assertEquals(2L, storage.load(owner, "s").contents().get("wheat"));
        } finally {
            pool.shutdown();
            other.close();
        }
    }

    @Test
    void aTierIsOnlyRaisedFromTheOneExpected() throws Exception {
        assertTrue(storage.upgrade(owner, "s", "agronomy", 0, 1));
        assertFalse(storage.upgrade(owner, "s", "agronomy", 0, 1), "a second purchase of the same tier is refused");
        assertTrue(storage.upgrade(owner, "s", "agronomy", 1, 2));
        assertEquals(2, storage.load(owner, "s").tiers().get("agronomy"));
        assertTrue(storage.load(owner, "other").tiers().isEmpty());
    }

    @Test
    void pickupSettingFallsBackUntilSet() throws Exception {
        assertTrue(storage.pickupEnabled(owner, true));
        assertFalse(storage.pickupEnabled(owner, false));
        storage.setPickup(owner, false);
        assertFalse(storage.pickupEnabled(owner, true));
        storage.setPickup(owner, true);
        assertTrue(storage.pickupEnabled(owner, false));
    }

    @Test
    void reopeningKeepsTheSchema() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "wheat", 4)));
        storage.close();
        storage = SackStorage.sqlite(new File(dir.toFile(), "sacks.db"));
        assertEquals(4L, storage.load(owner, "s").contents().get("wheat"));
    }

    @Test
    void moveAddsContentsKeepsTheHigherSizeAndCanBeRepeated() throws Exception {
        UUID other = UUID.randomUUID();
        storage.apply(List.of(new SackStorage.Delta(owner, "coop", "wheat", 100),
                new SackStorage.Delta(owner, "coop", "carrot", 7),
                new SackStorage.Delta(owner, "solo", "wheat", 5)));
        storage.upgrade(owner, "coop", "agronomy", 0, 3);
        storage.upgrade(owner, "solo", "agronomy", 0, 1);
        storage.upgrade(owner, "solo", "mining", 0, 2);

        assertEquals(107, storage.move(owner, "coop", owner, "solo", true));
        assertEquals(0, storage.move(owner, "coop", owner, "solo", true), "a repeated payout moves nothing");

        SackStorage.Snapshot solo = storage.load(owner, "solo");
        assertEquals(105L, solo.contents().get("wheat"));
        assertEquals(7L, solo.contents().get("carrot"));
        assertEquals(3, solo.tiers().get("agronomy"));
        assertEquals(2, solo.tiers().get("mining"));
        assertTrue(storage.load(owner, "coop").contents().isEmpty());
        assertTrue(storage.load(owner, "coop").tiers().isEmpty());

        storage.apply(List.of(new SackStorage.Delta(other, "coop", "wheat", 9)));
        storage.upgrade(other, "coop", "agronomy", 0, 4);
        storage.move(other, "coop", owner, "coop", false);
        assertEquals(9L, storage.load(owner, "coop").contents().get("wheat"));
        assertTrue(storage.load(owner, "coop").tiers().isEmpty(), "a forfeit claim moves contents, not sizes");
        assertTrue(storage.load(other, "coop").tiers().containsKey("agronomy"));
    }

    @Test
    void deleteRemovesOneScopeOnly() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "gone", "wheat", 10),
                new SackStorage.Delta(owner, "kept", "wheat", 1)));
        storage.upgrade(owner, "gone", "agronomy", 0, 2);
        storage.delete(owner, "gone");
        assertTrue(storage.load(owner, "gone").contents().isEmpty());
        assertTrue(storage.load(owner, "gone").tiers().isEmpty());
        assertEquals(1L, storage.load(owner, "kept").contents().get("wheat"));
    }

    @Test
    void anUpgradePaidFromTheSackTakesTheItemsOrNothing() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "diamond", 5)));
        assertFalse(storage.upgrade(owner, "s", "mining", 0, 1, java.util.Map.of("diamond", 6L)));
        assertEquals(5L, storage.load(owner, "s").contents().get("diamond"), "nothing taken when short");
        assertTrue(storage.load(owner, "s").tiers().isEmpty() || storage.load(owner, "s").tiers().get("mining") == 0,
                "and no size bought");
        assertTrue(storage.upgrade(owner, "s", "mining", 0, 1, java.util.Map.of("diamond", 3L)));
        assertEquals(2L, storage.load(owner, "s").contents().get("diamond"));
        assertEquals(1, storage.load(owner, "s").tiers().get("mining"));
        assertFalse(storage.upgrade(owner, "s", "mining", 0, 1, java.util.Map.of("diamond", 1L)),
                "a size bought elsewhere refuses, and the items stay");
        assertEquals(2L, storage.load(owner, "s").contents().get("diamond"));
    }

    @Test
    void aConversionOnlyGoesThroughWhenTheRowsStillHoldIt() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "cobblestone", 100)));
        List<SackStorage.Conversion> steps = List.of(new SackStorage.Conversion("cobblestone", 160, "ench", 1));
        assertFalse(storage.convert(owner, "s", steps), "a withdrawal took some first");
        assertEquals(java.util.Map.of("cobblestone", 100L), storage.load(owner, "s").contents());
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "cobblestone", 330)));
        assertTrue(storage.convert(owner, "s", List.of(new SackStorage.Conversion("cobblestone", 320, "ench", 2),
                new SackStorage.Conversion("ench", 2, "block", 1))));
        assertEquals(java.util.Map.of("cobblestone", 110L, "block", 1L), storage.load(owner, "s").contents());
        assertFalse(storage.convert(owner, "s", List.of(new SackStorage.Conversion("cobblestone", 100, "ench", 1),
                new SackStorage.Conversion("ench", 5, "block", 1))), "a later step short undoes the earlier ones");
        assertEquals(java.util.Map.of("cobblestone", 110L, "block", 1L), storage.load(owner, "s").contents());
    }

    @Test
    void clearAllEmptiesItemsNoSackListsAnyMore() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "wheat", 7),
                new SackStorage.Delta(owner, "s", "old_item", 2), new SackStorage.Delta(owner, "t", "wheat", 1)));
        assertEquals(java.util.Map.of("wheat", 7L, "old_item", 2L), storage.clearAll(owner, "s"));
        assertTrue(storage.load(owner, "s").contents().isEmpty());
        assertEquals(1L, storage.load(owner, "t").contents().get("wheat"));
    }

    @Test
    void clearEmptiesOnlyTheGivenItems() throws Exception {
        storage.apply(List.of(new SackStorage.Delta(owner, "s", "wheat", 7),
                new SackStorage.Delta(owner, "s", "carrot", 2), new SackStorage.Delta(owner, "t", "wheat", 1)));
        assertEquals(java.util.Map.of("wheat", 7L), storage.clear(owner, "s", List.of("wheat", "potato")));
        assertEquals(java.util.Map.of("carrot", 2L), storage.load(owner, "s").contents());
        assertEquals(1L, storage.load(owner, "t").contents().get("wheat"), "other scopes stay");
    }

    @Test
    void pickupChoicesLogAndScopesAreKept() throws Exception {
        storage.setPickupOff(owner, "sack:mining", true);
        storage.setPickupOff(owner, "sack:mining", true);
        storage.setPickupOff(owner, "item:wheat", true);
        storage.setPickupOff(owner, "item:wheat", false);
        assertEquals(java.util.Set.of("sack:mining"), storage.pickupOff(owner));

        storage.log(owner, "s", "Admin", "admin-give", "wheat", 5);
        storage.log(owner, "s", "P", "withdraw", "wheat", 2);
        List<SackStorage.LogLine> lines = storage.logOf(owner, 0, 10);
        assertEquals(2, lines.size());
        assertEquals("withdraw", lines.get(0).action(), "newest first");
        assertEquals(1, storage.logOf(owner, 1, 10).size());
        assertEquals(2, storage.pruneLog(System.currentTimeMillis() + 1));
        assertTrue(storage.logOf(owner, 0, 10).isEmpty());

        storage.apply(List.of(new SackStorage.Delta(owner, "b", "wheat", 1)));
        storage.upgrade(owner, "a", "mining", 0, 1);
        assertEquals(List.of("a", "b"), storage.scopesOf(owner));
    }

    @Test
    void addedTablesCanBeCreatedAgain() throws Exception {
        storage.addedTables();
        storage.close();
        storage = SackStorage.sqlite(new File(dir.toFile(), "sacks.db"));
        storage.setPickupOff(owner, "sack:x", true);
        assertEquals(java.util.Set.of("sack:x"), storage.pickupOff(owner));
    }
}
