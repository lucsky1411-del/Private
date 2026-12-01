package dev.combatdata.core;

import java.util.List;

/** Blocks that changed near the fight since the last check; state null = air (broken). */
public record BlockChangeEvent(long t, List<Change> changes) implements Event {
    public record Change(int x, int y, int z, String state) {
    }

    @Override
    public Event withT(long newT) {
        return new BlockChangeEvent(newT, changes);
    }
}
