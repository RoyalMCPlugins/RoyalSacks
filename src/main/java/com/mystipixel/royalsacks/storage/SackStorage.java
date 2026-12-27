package com.mystipixel.royalsacks.storage;

import com.mystipixel.royalcommon.storage.Database;
import com.mystipixel.royalcommon.storage.Dialect;
import com.mystipixel.royalcommon.storage.SchemaVersion;
import com.mystipixel.royalcommon.storage.TxRunner;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Sack contents over HikariCP (SQLite or MySQL). The rows are the truth: every change is a delta applied in
 * SQL ({@code qty = qty + ?}) and a withdrawal only commits when the row still holds enough, so servers
 * sharing one MySQL database can never both spend the same items. Call everything on the plugin's database
 * thread.
 */
public final class SackStorage {

    static final int SCHEMA_VERSION = 1;
    private static final int LOCK_WAIT_SECONDS = 10;

    /** Contents and unlocked tiers of one player's sacks in one scope. */
    public record Snapshot(Map<String, Long> contents, Map<String, Integer> tiers) {
    }

    /** One pending change to a row, positive for a deposit. */
    public record Delta(UUID owner, String scope, String itemId, long qty) {
    }

    public record MySqlSettings(String host, int port, String database, String username, String password,
                                String properties, int poolSize) {
    }

    private final HikariDataSource dataSource;
    private final TxRunner db;
    private final Dialect dialect;

    private SackStorage(HikariDataSource dataSource) throws SQLException {
        this.dataSource = dataSource;
        this.db = new TxRunner(dataSource);
        this.dialect = db.dialect();
    }

    /** {@code storage.type}; mariadb is the same as mysql, and anything unknown stays on SQLite with an error. */
    public static boolean usesMysql(String raw, File sqliteFile, Logger logger) {
        switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "MYSQL" -> {
                return true;
            }
            case "MARIADB" -> {
                if (sqliteFile.exists()) {
                    // versions up to 2026.52.3 used the file without a word when they read MARIADB
                    logger.warning("storage.type is MARIADB, so sacks are kept in that database. "
                            + sqliteFile.getName() + " in this folder is not read any more. If your players' sacks"
                            + " are empty, they are in that file: set storage.type to SQLITE to go on using it.");
                }
                return true;
            }
            case "SQLITE" -> {
                return false;
            }
            default -> {
                logger.severe("storage.type '" + raw + "' is not a storage type: use SQLITE, MYSQL or MARIADB."
                        + " Using SQLITE (" + sqliteFile.getName() + ") until it is fixed.");
                return false;
            }
        }
    }

    public static SackStorage sqlite(File file) throws SQLException {
        loadDriver("org.sqlite.JDBC");
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("RoyalSacks");
        hikari.setJdbcUrl("jdbc:sqlite:" + file.getAbsolutePath());
        hikari.setDriverClassName("org.sqlite.JDBC");
        hikari.setMaximumPoolSize(SqliteSettings.POOL_SIZE);
        hikari.setDataSourceProperties(SqliteSettings.properties());
        return open(hikari);
    }

    public static SackStorage mysql(MySqlSettings my) throws SQLException {
        loadDriver("com.mysql.cj.jdbc.Driver");
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("RoyalSacks");
        hikari.setJdbcUrl("jdbc:mysql://" + my.host() + ":" + my.port() + "/" + my.database() + "?" + my.properties());
        hikari.setDriverClassName("com.mysql.cj.jdbc.Driver");
        hikari.setUsername(my.username());
        hikari.setPassword(my.password());
        hikari.setMaximumPoolSize(Math.max(1, my.poolSize()));
        // a server that hangs in the middle of a save must not hold up this one for InnoDB's 50 seconds
        hikari.setConnectionInitSql(Database.lockWaitSql(LOCK_WAIT_SECONDS));
        return open(hikari);
    }

    private static SackStorage open(HikariConfig hikari) throws SQLException {
        HikariDataSource dataSource = new HikariDataSource(hikari);
        try {
            SackStorage storage = new SackStorage(dataSource);
            storage.migrate();
            storage.addedTables();
            return storage;
        } catch (SQLException | RuntimeException e) {
            dataSource.close();
            throw e;
        }
    }

    // the plugin's class loader holds the drivers Paper's library loader fetched
    private static void loadDriver(String driverClass) {
        try {
            Class.forName(driverClass, true, SackStorage.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            Logger.getLogger("RoyalSacks").warning("JDBC driver not found: " + driverClass);
        }
    }

    public Dialect dialect() {
        return dialect;
    }

    // servers sharing a MySQL database that start together take turns here; the second finds nothing to do
    private void migrate() throws SQLException {
        new SchemaVersion(db, "sacks").ensure(SCHEMA_VERSION, (c, d, from, to) -> {
            if (from < 1) {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_contents ("
                            + "owner VARCHAR(36) NOT NULL, "
                            + "scope VARCHAR(64) NOT NULL, "
                            + "item_id VARCHAR(128) NOT NULL, "
                            + "qty BIGINT NOT NULL DEFAULT 0, "
                            + "PRIMARY KEY (owner, scope, item_id))");
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_tiers ("
                            + "owner VARCHAR(36) NOT NULL, "
                            + "scope VARCHAR(64) NOT NULL, "
                            + "sack_id VARCHAR(64) NOT NULL, "
                            + "tier INT NOT NULL DEFAULT 0, "
                            + "PRIMARY KEY (owner, scope, sack_id))");
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_players ("
                            + "owner VARCHAR(36) NOT NULL PRIMARY KEY, "
                            + "pickup INT NOT NULL DEFAULT 1)");
                }
            }
        });
    }

    public Snapshot load(UUID owner, String scope) throws SQLException {
        Map<String, Long> contents = new HashMap<>();
        Map<String, Integer> tiers = new HashMap<>();
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT item_id, qty FROM sack_contents WHERE owner = ? AND scope = ? AND qty > 0")) {
                st.setString(1, owner.toString());
                st.setString(2, scope);
                try (ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        contents.put(rs.getString(1), rs.getLong(2));
                    }
                }
            }
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT sack_id, tier FROM sack_tiers WHERE owner = ? AND scope = ?")) {
                st.setString(1, owner.toString());
                st.setString(2, scope);
                try (ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        tiers.put(rs.getString(1), rs.getInt(2));
                    }
                }
            }
        }
        return new Snapshot(contents, tiers);
    }

    /** Applies every delta in one transaction, or none of them. */
    public void apply(List<Delta> deltas) throws SQLException {
        if (deltas.isEmpty()) {
            return;
        }
        String upsert = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE qty = qty + VALUES(qty)"
                : "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(owner, scope, item_id) DO UPDATE SET qty = qty + excluded.qty";
        db.inTransaction(tx -> {
            try (PreparedStatement st = tx.connection().prepareStatement(upsert)) {
                for (Delta d : deltas) {
                    st.setString(1, d.owner().toString());
                    st.setString(2, d.scope());
                    st.setString(3, d.itemId());
                    st.setLong(4, d.qty());
                    st.addBatch();
                }
                st.executeBatch();
            }
            return null;
        });
    }

    /** Takes {@code qty} out of a sack if it still holds that many. Returns whether it did. */
    public boolean withdraw(UUID owner, String scope, String itemId, long qty) throws SQLException {
        return db.inTransaction(tx -> {
            try (PreparedStatement st = tx.connection().prepareStatement(
                    "UPDATE sack_contents SET qty = qty - ? WHERE owner = ? AND scope = ? AND item_id = ? AND qty >= ?")) {
                st.setLong(1, qty);
                st.setString(2, owner.toString());
                st.setString(3, scope);
                st.setString(4, itemId);
                st.setLong(5, qty);
                return st.executeUpdate() == 1;
            }
        });
    }

    /**
     * Raises a sack from {@code expected} to {@code tier}. Refused when another server already changed it,
     * so a tier is never paid for twice.
     */
    public boolean upgrade(UUID owner, String scope, String sackId, int expected, int tier) throws SQLException {
        return upgrade(owner, scope, sackId, expected, tier, Map.of());
    }

    /**
     * As {@link #upgrade(UUID, String, String, int, int)}, also taking {@code fromSacks} (item id to amount) out of
     * the same owner's sacks in the same transaction: nothing changes unless all of it is there.
     */
    public boolean upgrade(UUID owner, String scope, String sackId, int expected, int tier,
                           Map<String, Long> fromSacks) throws SQLException {
        try {
            return upgradeTx(owner, scope, sackId, expected, tier, fromSacks);
        } catch (NotEnough e) {
            return false;
        }
    }

    // thrown inside a transaction to undo it when the sack no longer holds an item cost
    private static final class NotEnough extends RuntimeException {
        NotEnough() {
            super(null, null, false, false);
        }
    }

    private boolean upgradeTx(UUID owner, String scope, String sackId, int expected, int tier,
                              Map<String, Long> fromSacks) throws SQLException {
        return db.inTransaction(tx -> {
            Connection c = tx.connection();
            for (Map.Entry<String, Long> cost : fromSacks.entrySet()) {
                if (cost.getValue() <= 0) {
                    continue;
                }
                try (PreparedStatement st = c.prepareStatement("UPDATE sack_contents SET qty = qty - ? "
                        + "WHERE owner = ? AND scope = ? AND item_id = ? AND qty >= ?")) {
                    st.setLong(1, cost.getValue());
                    st.setString(2, owner.toString());
                    st.setString(3, scope);
                    st.setString(4, cost.getKey());
                    st.setLong(5, cost.getValue());
                    if (st.executeUpdate() != 1) {
                        // rolls the whole transaction back
                        throw new NotEnough();
                    }
                }
            }
            try (PreparedStatement st = c.prepareStatement(tx.dialect().insertIgnore()
                    + " INTO sack_tiers (owner, scope, sack_id, tier) VALUES (?, ?, ?, 0)")) {
                st.setString(1, owner.toString());
                st.setString(2, scope);
                st.setString(3, sackId);
                st.executeUpdate();
            }
            try (PreparedStatement st = c.prepareStatement(
                    "UPDATE sack_tiers SET tier = ? WHERE owner = ? AND scope = ? AND sack_id = ? AND tier = ?")) {
                st.setInt(1, tier);
                st.setString(2, owner.toString());
                st.setString(3, scope);
                st.setString(4, sackId);
                st.setInt(5, expected);
                if (st.executeUpdate() == 1) {
                    return true;
                }
            }
            // refused: any items taken above go back with the rollback (the insert of a 0 row too)
            throw new NotEnough();
        });
    }

    /**
     * Moves everything stored under one owner and scope onto another, adding to what is there, in one
     * transaction; with {@code tiers}, the target keeps the higher of the two sizes of each sack. Repeating it
     * finds nothing left to move. Returns how many items moved.
     */
    public long move(UUID fromOwner, String fromScope, UUID toOwner, String toScope, boolean tiers) throws SQLException {
        if (fromOwner.equals(toOwner) && fromScope.equals(toScope)) {
            return 0;
        }
        return db.inTransaction(tx -> moveRows(tx.connection(), fromOwner, fromScope, toOwner, toScope,
                tiers ? Sizes.KEEP_HIGHER : Sizes.STAY));
    }

    /** What a move does with the sizes bought under the old key. */
    public enum Sizes {
        /** The target keeps the higher of the two sizes of each sack; the old ones are deleted. */
        KEEP_HIGHER,
        /** The old ones are deleted, the target keeps its own (a forfeit claim). */
        DROP,
        /** They stay where they are. */
        STAY
    }

    /**
     * The move itself, inside the caller's transaction: contents and coins owed are added to the target, sizes
     * as {@code sizes} says, and the old rows are deleted. Returns how many items moved.
     */
    public long moveRows(Connection c, UUID fromOwner, String fromScope, UUID toOwner, String toScope, Sizes sizes)
            throws SQLException {
        if (fromOwner.equals(toOwner) && fromScope.equals(toScope)) {
            return 0;
        }
        String addContents = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE qty = qty + VALUES(qty)"
                : "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(owner, scope, item_id) DO UPDATE SET qty = qty + excluded.qty";
        String keepHigher = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_tiers (owner, scope, sack_id, tier) VALUES (?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE tier = GREATEST(tier, VALUES(tier))"
                : "INSERT INTO sack_tiers (owner, scope, sack_id, tier) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(owner, scope, sack_id) DO UPDATE SET tier = MAX(tier, excluded.tier)";
        String lock = dialect == Dialect.MYSQL ? " FOR UPDATE" : "";
        {
            long moved = 0;
            Map<String, Long> contents = new HashMap<>();
            // locked on MySQL, so another server's deposit can't land between the read and the delete
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT item_id, qty FROM sack_contents WHERE owner = ? AND scope = ? AND qty > 0" + lock)) {
                st.setString(1, fromOwner.toString());
                st.setString(2, fromScope);
                try (ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        contents.put(rs.getString(1), rs.getLong(2));
                    }
                }
            }
            try (PreparedStatement st = c.prepareStatement(addContents)) {
                for (Map.Entry<String, Long> e : contents.entrySet()) {
                    st.setString(1, toOwner.toString());
                    st.setString(2, toScope);
                    st.setString(3, e.getKey());
                    st.setLong(4, e.getValue());
                    st.addBatch();
                    moved += e.getValue();
                }
                st.executeBatch();
            }
            if (sizes == Sizes.KEEP_HIGHER) {
                Map<String, Integer> bought = new HashMap<>();
                try (PreparedStatement st = c.prepareStatement(
                        "SELECT sack_id, tier FROM sack_tiers WHERE owner = ? AND scope = ? AND tier > 0" + lock)) {
                    st.setString(1, fromOwner.toString());
                    st.setString(2, fromScope);
                    try (ResultSet rs = st.executeQuery()) {
                        while (rs.next()) {
                            bought.put(rs.getString(1), rs.getInt(2));
                        }
                    }
                }
                try (PreparedStatement st = c.prepareStatement(keepHigher)) {
                    for (Map.Entry<String, Integer> e : bought.entrySet()) {
                        st.setString(1, toOwner.toString());
                        st.setString(2, toScope);
                        st.setString(3, e.getKey());
                        st.setInt(4, e.getValue());
                        st.addBatch();
                    }
                    st.executeBatch();
                }
            }
            double owed = takeOwedRows(c, fromOwner, fromScope);
            if (owed > 0) {
                addOwedRow(c, toOwner, toScope, owed);
            }
            deleteRows(c, fromOwner, fromScope, sizes != Sizes.STAY);
            return moved;
        }
    }

    /** Removes everything stored under one owner and scope (a deleted profile). */
    public void delete(UUID owner, String scope) throws SQLException {
        db.inTransaction(tx -> {
            deleteRows(tx.connection(), owner, scope, true);
            return null;
        });
    }

    private static void deleteRows(Connection c, UUID owner, String scope, boolean tiers) throws SQLException {
        for (String table : tiers ? List.of("sack_contents", "sack_tiers", "sack_owed")
                : List.of("sack_contents", "sack_owed")) {
            try (PreparedStatement st = c.prepareStatement("DELETE FROM " + table + " WHERE owner = ? AND scope = ?")) {
                st.setString(1, owner.toString());
                st.setString(2, scope);
                st.executeUpdate();
            }
        }
    }

    /**
     * Tables added after schema 1. They are only ever added to, so they are created when missing instead of
     * raising the schema version: an older RoyalSacks still starts on the same database and ignores them.
     */
    void addedTables() throws SQLException {
        String logId = dialect == Dialect.MYSQL ? "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY"
                : "id INTEGER PRIMARY KEY AUTOINCREMENT";
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            // a row per sack ("sack:<id>") or item ("item:<id>") the player turned auto-pickup off for
            st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_pickup_off ("
                    + "owner VARCHAR(36) NOT NULL, "
                    + "entry VARCHAR(200) NOT NULL, "
                    + "PRIMARY KEY (owner, entry))");
            // coins a failed upgrade owes back to a profile the player had left by then, paid when they return
            st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_owed ("
                    + "owner VARCHAR(36) NOT NULL, "
                    + "scope VARCHAR(64) NOT NULL, "
                    + "coins DOUBLE NOT NULL, "
                    + "PRIMARY KEY (owner, scope))");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS sack_log ("
                    + logId + ", "
                    + "at BIGINT NOT NULL, "
                    + "owner VARCHAR(36) NOT NULL, "
                    + "scope VARCHAR(64) NOT NULL, "
                    + "actor VARCHAR(64) NOT NULL, "
                    + "action VARCHAR(32) NOT NULL, "
                    + "item_id VARCHAR(128) NOT NULL, "
                    + "qty BIGINT NOT NULL)");
            if (dialect == Dialect.MYSQL) {
                try {
                    st.executeUpdate("CREATE INDEX sack_log_owner ON sack_log (owner, at)");
                } catch (SQLException exists) {
                    // MySQL has no CREATE INDEX IF NOT EXISTS; a second start finds it there
                }
            } else {
                st.executeUpdate("CREATE INDEX IF NOT EXISTS sack_log_owner ON sack_log (owner, at)");
            }
        }
    }

    /** Adds coins owed to one owner and scope. */
    public void addOwed(UUID owner, String scope, double coins) throws SQLException {
        db.inTransaction(tx -> {
            addOwedRow(tx.connection(), owner, scope, coins);
            return null;
        });
    }

    /** Takes out (and deletes) the coins owed to one owner and scope; 0 when none. */
    public double takeOwed(UUID owner, String scope) throws SQLException {
        return db.inTransaction(tx -> takeOwedRows(tx.connection(), owner, scope));
    }

    private void addOwedRow(Connection c, UUID owner, String scope, double coins) throws SQLException {
        String upsert = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_owed (owner, scope, coins) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE coins = coins + VALUES(coins)"
                : "INSERT INTO sack_owed (owner, scope, coins) VALUES (?, ?, ?) "
                + "ON CONFLICT(owner, scope) DO UPDATE SET coins = coins + excluded.coins";
        try (PreparedStatement st = c.prepareStatement(upsert)) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            st.setDouble(3, coins);
            st.executeUpdate();
        }
    }

    private double takeOwedRows(Connection c, UUID owner, String scope) throws SQLException {
        double coins = 0;
        try (PreparedStatement st = c.prepareStatement("SELECT coins FROM sack_owed WHERE owner = ? AND scope = ?"
                + (dialect == Dialect.MYSQL ? " FOR UPDATE" : ""))) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) {
                    coins = rs.getDouble(1);
                }
            }
        }
        if (coins != 0) {
            try (PreparedStatement st = c.prepareStatement("DELETE FROM sack_owed WHERE owner = ? AND scope = ?")) {
                st.setString(1, owner.toString());
                st.setString(2, scope);
                st.executeUpdate();
            }
        }
        return coins;
    }

    /** The database the sacks are in, for moves another component runs in its own transaction. */
    public TxRunner tx() {
        return db;
    }

    /** The sacks ("sack:<id>") and items ("item:<id>") the player turned auto-pickup off for. */
    public java.util.Set<String> pickupOff(UUID owner) throws SQLException {
        java.util.Set<String> off = new java.util.HashSet<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement st = c.prepareStatement("SELECT entry FROM sack_pickup_off WHERE owner = ?")) {
            st.setString(1, owner.toString());
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    off.add(rs.getString(1));
                }
            }
        }
        return off;
    }

    public void setPickupOff(UUID owner, String entry, boolean off) throws SQLException {
        String sql = off
                ? (dialect == Dialect.MYSQL ? "INSERT IGNORE" : "INSERT OR IGNORE") + " INTO sack_pickup_off (owner, entry) VALUES (?, ?)"
                : "DELETE FROM sack_pickup_off WHERE owner = ? AND entry = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement st = c.prepareStatement(sql)) {
            st.setString(1, owner.toString());
            st.setString(2, entry);
            st.executeUpdate();
        }
    }

    /** One compacting step: {@code fromQty} of {@code from} become {@code intoQty} of {@code into}. */
    public record Conversion(String from, long fromQty, String into, long intoQty) {
    }

    /**
     * Applies compacting steps in order, in one transaction, each only if the row still holds what it uses up.
     * Returns false, changing nothing, when one doesn't.
     */
    public boolean convert(UUID owner, String scope, List<Conversion> steps) throws SQLException {
        String upsert = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE qty = qty + VALUES(qty)"
                : "INSERT INTO sack_contents (owner, scope, item_id, qty) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(owner, scope, item_id) DO UPDATE SET qty = qty + excluded.qty";
        try {
            return db.inTransaction(tx -> {
                for (Conversion step : steps) {
                    try (PreparedStatement st = tx.connection().prepareStatement("UPDATE sack_contents SET qty = qty - ? "
                            + "WHERE owner = ? AND scope = ? AND item_id = ? AND qty >= ?")) {
                        st.setLong(1, step.fromQty());
                        st.setString(2, owner.toString());
                        st.setString(3, scope);
                        st.setString(4, step.from());
                        st.setLong(5, step.fromQty());
                        if (st.executeUpdate() != 1) {
                            throw new NotEnough();
                        }
                    }
                    try (PreparedStatement st = tx.connection().prepareStatement(upsert)) {
                        st.setString(1, owner.toString());
                        st.setString(2, scope);
                        st.setString(3, step.into());
                        st.setLong(4, step.intoQty());
                        st.executeUpdate();
                    }
                }
                return true;
            });
        } catch (NotEnough e) {
            return false;
        }
    }

    /** Deletes every item from one owner's sacks in one scope (sizes stay). Returns what was there, by item. */
    public Map<String, Long> clearAll(UUID owner, String scope) throws SQLException {
        List<String> items = new java.util.ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT item_id FROM sack_contents WHERE owner = ? AND scope = ?")) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    items.add(rs.getString(1));
                }
            }
        }
        return clear(owner, scope, items);
    }

    /** Deletes the given items from one owner's sacks in one scope. Returns what was there, by item. */
    public Map<String, Long> clear(UUID owner, String scope, java.util.Collection<String> items) throws SQLException {
        return db.inTransaction(tx -> {
            Map<String, Long> removed = new java.util.LinkedHashMap<>();
            for (String item : items) {
                try (PreparedStatement st = tx.connection().prepareStatement("SELECT qty FROM sack_contents "
                        + "WHERE owner = ? AND scope = ? AND item_id = ?" + tx.dialect().forUpdate())) {
                    st.setString(1, owner.toString());
                    st.setString(2, scope);
                    st.setString(3, item);
                    try (ResultSet rs = st.executeQuery()) {
                        if (!rs.next() || rs.getLong(1) == 0) {
                            continue;
                        }
                        removed.put(item, rs.getLong(1));
                    }
                }
                try (PreparedStatement st = tx.connection().prepareStatement(
                        "DELETE FROM sack_contents WHERE owner = ? AND scope = ? AND item_id = ?")) {
                    st.setString(1, owner.toString());
                    st.setString(2, scope);
                    st.setString(3, item);
                    st.executeUpdate();
                }
            }
            return removed;
        });
    }

    /** One line of the change log, for support questions. */
    public record LogLine(long at, String scope, String actor, String action, String itemId, long qty) {
    }

    public void log(UUID owner, String scope, String actor, String action, String itemId, long qty) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement st = c.prepareStatement(
                "INSERT INTO sack_log (at, owner, scope, actor, action, item_id, qty) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            st.setLong(1, System.currentTimeMillis());
            st.setString(2, owner.toString());
            st.setString(3, scope);
            st.setString(4, actor.length() > 64 ? actor.substring(0, 64) : actor);
            st.setString(5, action);
            st.setString(6, itemId);
            st.setLong(7, qty);
            st.executeUpdate();
        }
    }

    /** The owner's newest log lines first, {@code limit} of them after skipping {@code offset}. */
    public List<LogLine> logOf(UUID owner, int offset, int limit) throws SQLException {
        List<LogLine> lines = new java.util.ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT at, scope, actor, action, item_id, qty FROM sack_log WHERE owner = ? "
                        + "ORDER BY at DESC, id DESC LIMIT ? OFFSET ?")) {
            st.setString(1, owner.toString());
            st.setInt(2, limit);
            st.setInt(3, offset);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    lines.add(new LogLine(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getLong(6)));
                }
            }
        }
        return lines;
    }

    /** Deletes log lines older than {@code before} (epoch millis). Returns how many. */
    public int pruneLog(long before) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement st = c.prepareStatement("DELETE FROM sack_log WHERE at < ?")) {
            st.setLong(1, before);
            return st.executeUpdate();
        }
    }

    /** The scopes the owner has anything stored or bought in, for looking up an offline player's sacks. */
    public List<String> scopesOf(UUID owner) throws SQLException {
        List<String> scopes = new java.util.ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT scope FROM sack_contents WHERE owner = ? UNION SELECT scope FROM sack_tiers WHERE owner = ?")) {
            st.setString(1, owner.toString());
            st.setString(2, owner.toString());
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    scopes.add(rs.getString(1));
                }
            }
        }
        java.util.Collections.sort(scopes);
        return scopes;
    }

    public boolean pickupEnabled(UUID owner, boolean fallback) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement st = c.prepareStatement("SELECT pickup FROM sack_players WHERE owner = ?")) {
            st.setString(1, owner.toString());
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getInt(1) == 1 : fallback;
            }
        }
    }

    public void setPickup(UUID owner, boolean enabled) throws SQLException {
        String sql = dialect == Dialect.MYSQL
                ? "INSERT INTO sack_players (owner, pickup) VALUES (?, ?) ON DUPLICATE KEY UPDATE pickup = VALUES(pickup)"
                : "INSERT INTO sack_players (owner, pickup) VALUES (?, ?) ON CONFLICT(owner) DO UPDATE SET pickup = excluded.pickup";
        db.inTransaction(tx -> {
            try (PreparedStatement st = tx.connection().prepareStatement(sql)) {
                st.setString(1, owner.toString());
                st.setInt(2, enabled ? 1 : 0);
                st.executeUpdate();
            }
            return null;
        });
    }

    public void close() {
        if (!dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
