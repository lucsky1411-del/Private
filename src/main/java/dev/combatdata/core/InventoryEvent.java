package dev.combatdata.core;

import java.util.List;

/**
 * Our whole inventory at one moment, recorded during fights whenever it changes. slots: 41 entries like the game's
 * inventory (0-8 hotbar, 9-35 main, 36-39 feet/legs/chest/head, 40 offhand), each "id*count", "+" after the id for
 * enchantment glint and "@n" for n% durability used; null = empty. selected: hotbar slot in hand.
 * Only our own: other players' inventories are not sent to the client.
 */
public record InventoryEvent(long t, int selected, List<String> slots) implements Event {
    public static final int SIZE = 41, HOTBAR = 9, FEET = 36, LEGS = 37, CHEST = 38, HEAD = 39, OFFHAND = 40;

    @Override
    public Event withT(long newT) {
        return new InventoryEvent(newT, selected, slots);
    }

    public String slot(int i) {
        return i >= 0 && i < slots.size() ? slots.get(i) : null;
    }

    /** Parsed slot: item id, glint, count, durability used in percent (-1 if none). */
    public record Stack(String id, boolean foil, int count, int damagePct) {
    }

    public static Stack parse(String s) {
        if (s == null || s.isEmpty()) return null;
        int at = s.lastIndexOf('@'), star = s.lastIndexOf('*');
        int dmg = -1, count = 1;
        String head = s;
        if (at > 0) {
            try { dmg = Integer.parseInt(s.substring(at + 1)); } catch (NumberFormatException ignored) { }
            head = s.substring(0, at);
        }
        star = head.lastIndexOf('*');
        if (star > 0) {
            try { count = Integer.parseInt(head.substring(star + 1)); } catch (NumberFormatException ignored) { }
            head = head.substring(0, star);
        }
        boolean foil = head.endsWith("+");
        if (foil) head = head.substring(0, head.length() - 1);
        return new Stack(head, foil, count, dmg);
    }

    public static String format(String id, boolean foil, int count, int damagePct) {
        return id + (foil ? "+" : "") + "*" + count + (damagePct >= 0 ? "@" + damagePct : "");
    }

    /** Total count of an item id over all slots. */
    public int count(String id) {
        String full = id.startsWith("minecraft:") ? id : "minecraft:" + id;
        int n = 0;
        for (String s : slots) {
            Stack st = parse(s);
            if (st != null && st.id().equals(full)) n += st.count();
        }
        return n;
    }
}
