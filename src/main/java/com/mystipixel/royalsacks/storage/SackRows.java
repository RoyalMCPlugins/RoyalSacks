package com.mystipixel.royalsacks.storage;

import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileRows;
import com.mystipixel.royalcommon.storage.Tx;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The sack tables, for the moves the shared profile helper makes: old sacks onto a profile when RoyalSkyblock is
 * added, a former coop member's sacks after a payout or a claim, and deletes. Contents and coins owed add up; on a
 * payout the higher size of each sack stays; a claimer gets the contents only and the former member's sizes go.
 */
public final class SackRows implements ProfileRows {

    static final List<String> TABLES = List.of("sack_contents", "sack_tiers", "sack_owed");
    // LIKE pattern: 8-4-4-4-12 characters
    static final String UUID_SHAPE = "________-____-____-____-____________";

    private final SackStorage storage;
    private final String perPlayerWord;

    public SackRows(SackStorage storage, String perPlayerWord) {
        this.storage = storage;
        this.perPlayerWord = perPlayerWord;
    }

    @Override
    public List<String> tables() {
        return TABLES;
    }

    @Override
    public boolean anyProfileRows(Connection c) throws SQLException {
        for (String table : TABLES) {
            // a RoyalSkyblock profile id; another profile plugin's scopes (by placeholder) are not
            try (PreparedStatement st = c.prepareStatement("SELECT 1 FROM " + table + " WHERE scope <> ? AND scope LIKE ?"
                    + " LIMIT 1")) {
                st.setString(1, perPlayerWord);
                st.setString(2, UUID_SHAPE);
                try (ResultSet rs = st.executeQuery()) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean hasRows(Connection c, ProfileKey key) throws SQLException {
        for (String table : TABLES) {
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT 1 FROM " + table + " WHERE owner = ? AND scope = ? LIMIT 1")) {
                st.setString(1, key.player().toString());
                st.setString(2, scope(key));
                try (ResultSet rs = st.executeQuery()) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public List<UUID> playersWithOldRows(Connection c, int limit) throws SQLException {
        Set<UUID> players = new LinkedHashSet<>();
        for (String table : TABLES) {
            if (players.size() >= limit) {
                break;
            }
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT DISTINCT owner FROM " + table + " WHERE scope = ? ORDER BY owner LIMIT ?")) {
                st.setString(1, perPlayerWord);
                st.setInt(2, limit);
                try (ResultSet rs = st.executeQuery()) {
                    while (rs.next() && players.size() < limit) {
                        try {
                            players.add(UUID.fromString(rs.getString(1)));
                        } catch (IllegalArgumentException notAPlayer) {
                            // a hand-written row; nothing to list it under
                        }
                    }
                }
            }
        }
        return new ArrayList<>(players);
    }

    @Override
    public void move(Tx tx, ProfileKey from, ProfileKey to, Why why) throws SQLException {
        SackStorage.Sizes sizes = why == Why.COOP_CLAIM ? SackStorage.Sizes.DROP : SackStorage.Sizes.KEEP_HIGHER;
        storage.moveRows(tx.connection(), from.player(), scope(from), to.player(), scope(to), sizes);
    }

    @Override
    public void delete(Tx tx, ProfileKey key) throws SQLException {
        for (String table : TABLES) {
            try (PreparedStatement st = tx.connection().prepareStatement(
                    "DELETE FROM " + table + " WHERE owner = ? AND scope = ?")) {
                st.setString(1, key.player().toString());
                st.setString(2, scope(key));
                st.executeUpdate();
            }
        }
    }

    private String scope(ProfileKey key) {
        return key.scope() == null ? perPlayerWord : key.scope();
    }
}
