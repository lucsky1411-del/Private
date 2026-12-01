package dev.combatdata.core;

import java.util.List;
import java.util.UUID;

/**
 * What a player holds and wears, recorded when it changes: item ids (null = empty) in the order
 * main hand, off hand, head, chest, legs, feet. Enchantment glint is kept as a "+" suffix ("minecraft:diamond_sword+").
 */
public record EquipEvent(long t, UUID id, List<String> items) implements Event {
    public static final int MAIN = 0, OFF = 1, HEAD = 2, CHEST = 3, LEGS = 4, FEET = 5, SLOTS = 6;

    @Override
    public Event withT(long newT) {
        return new EquipEvent(newT, id, items);
    }

    public String item(int slot) {
        return slot < items.size() ? items.get(slot) : null;
    }
}
