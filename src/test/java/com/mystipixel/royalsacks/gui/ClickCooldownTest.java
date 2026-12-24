package com.mystipixel.royalsacks.gui;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClickCooldownTest {

    @Test
    void aSecondPressWithinTheCooldownIsIgnored() {
        AtomicLong now = new AtomicLong(10_000);
        ClickCooldown cooldown = new ClickCooldown(1000, now::get);
        UUID player = UUID.randomUUID();

        assertTrue(cooldown.tryAcquire(player));
        now.addAndGet(150);
        assertFalse(cooldown.tryAcquire(player), "a double click buys one size");
        assertTrue(cooldown.tryAcquire(UUID.randomUUID()), "other players are not held up");
        now.addAndGet(1000);
        assertTrue(cooldown.tryAcquire(player));
    }
}
