package dev.combatdata.core;

import java.util.Map;

/**
 * Snapshot of our own inventory (all slots, armor and offhand included): item id to total count.
 * Recorded when the contents change, at most every few seconds. Used to recognise the game mode (kit).
 */
public record KitEvent(long t, Map<String, Integer> items) implements Event {
    @Override
    public Event withT(long newT) {
        return new KitEvent(newT, items);
    }

    public int count(String id) {
        Integer n = items.get(id.startsWith("minecraft:") ? id : "minecraft:" + id);
        return n == null ? 0 : n;
    }

    /** Count of all items whose id ends with the suffix, e.g. "_sword". */
    public int countSuffix(String suffix) {
        int n = 0;
        for (Map.Entry<String, Integer> e : items.entrySet()) if (e.getKey().endsWith(suffix)) n += e.getValue();
        return n;
    }

    public int countPrefix(String prefix) {
        String p = prefix.startsWith("minecraft:") ? prefix : "minecraft:" + prefix;
        int n = 0;
        for (Map.Entry<String, Integer> e : items.entrySet()) if (e.getKey().startsWith(p)) n += e.getValue();
        return n;
    }
}
