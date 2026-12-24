package com.mystipixel.royalsacks.sack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class TierOrderCheckTest {

    @Test
    void onlySizesAddedAtTheEndAreQuiet() {
        assertNull(TierOrderCheck.problem(List.of(), List.of(100L, 1000L)), "first run");
        assertNull(TierOrderCheck.problem(List.of(100L, 1000L), List.of(100L, 1000L, 5000L)));
        assertNotNull(TierOrderCheck.problem(List.of(100L, 1000L), List.of(100L, 500L, 1000L)), "inserted");
        assertNotNull(TierOrderCheck.problem(List.of(100L, 1000L, 5000L), List.of(100L, 5000L)), "removed");
    }
}
