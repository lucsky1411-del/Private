package dev.combatdata.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static dev.combatdata.core.Lang.t;

/**
 * Game mode (kit) of a recording, recognised from our inventory snapshots and from what happened in the fight.
 * Each mode gets a score from its signature items and actions; the best one wins. Confidence depends on the
 * source (inventory seen directly vs only weapons from attacks) and on how clear the winner is.
 */
public enum GameMode {
    SWORD, AXE_SHIELD, MACE, CRYSTAL, POT, UHC, SMP, BOW, UNKNOWN;

    public String label() {
        return switch (this) {
            case SWORD -> t("Меч", "Sword", "Schwert");
            case AXE_SHIELD -> t("Топор и щит", "Axe & shield", "Axt & Schild");
            case MACE -> t("Булава", "Mace", "Streitkolben");
            case CRYSTAL -> "Crystal PvP";
            case POT -> "Pot PvP";
            case UHC -> "UHC";
            case SMP -> "SMP";
            case BOW -> t("Лук", "Bow", "Bogen");
            case UNKNOWN -> t("Не определён", "Unknown", "Unbekannt");
        };
    }

    public String description() {
        return switch (this) {
            case SWORD -> t("Чистый меч: точность, дистанция, jump reset", "Pure sword: aim, spacing, jump reset",
                    "Reines Schwert: Zielen, Abstand, Jump Reset");
            case AXE_SHIELD -> t("Щит, выбивание щита топором, смена оружия", "Shield, axe shield-disable, weapon switching",
                    "Schild, Schild-Deaktivierung mit der Axt, Waffenwechsel");
            case MACE -> t("Удары с высоты, заряд ветра, элитры", "Smashes from height, wind charges, elytra",
                    "Smashes aus der Höhe, Windkugeln, Elytren");
            case CRYSTAL -> t("Обсидиан, кристаллы, якоря, тотемы", "Obsidian, crystals, anchors, totems",
                    "Obsidian, Kristalle, Anker, Totems");
            case POT -> t("Взрывные зелья лечения, перлы", "Splash healing potions, pearls", "Heil-Wurftränke, Perlen");
            case UHC -> t("Лук, вёдра, паутина, золотые яблоки", "Bow, buckets, cobwebs, golden apples",
                    "Bogen, Eimer, Spinnennetze, goldene Äpfel");
            case SMP -> t("Тотемы, перлы, яблоки, щит", "Totems, pearls, gapples, shield", "Totems, Perlen, Äpfel, Schild");
            case BOW -> t("Стрельба из лука", "Bow fighting", "Bogenkampf");
            case UNKNOWN -> t("Слишком мало данных", "Too little data", "Zu wenige Daten");
        };
    }

    public record Score(GameMode mode, double score) {
    }

    /**
     * mode: the winner. confidence: evidence of the source plus how clear the lead is. source: what the decision
     * rests on, for the info line. ranking: all modes with a score above zero, best first.
     */
    public record Result(GameMode mode, Evidence.Confidence confidence, String source, List<Score> ranking) {
    }

    /** Signals summed over a recording (or a filtered part of it). */
    public static final class Signals {
        public KitEvent kit;
        public int kits;
        public int pearls, pots, drinks, gapples, totems, crystals, crystalBreaks, anchors, arrows, rods, winds, webs;
        public int shieldDisables, maceSmashes;
        public int swordAttacks, axeAttacks, maceAttacks, otherAttacks;

        public int actions() {
            return pearls + pots + drinks + gapples + totems + crystals + crystalBreaks + anchors + arrows + rods + winds
                    + webs + shieldDisables + maceSmashes;
        }

        public int attacks() {
            return swordAttacks + axeAttacks + maceAttacks + otherAttacks;
        }
    }

    public static Signals signals(List<Event> events) {
        Signals s = new Signals();
        for (Event e : events) {
            switch (e) {
                case KitEvent k -> {
                    // The fullest snapshot is the kit; later ones are partly used up.
                    if (s.kit == null || total(k) >= total(s.kit)) s.kit = k;
                    s.kits++;
                }
                case ActionEvent a when a.self() -> {
                    switch (a.action()) {
                        case PEARL -> s.pearls++;
                        case SPLASH_POTION -> s.pots++;
                        case DRINK -> s.drinks++;
                        case GAPPLE -> s.gapples++;
                        case TOTEM_POP -> s.totems++;
                        case CRYSTAL_PLACE -> s.crystals++;
                        case CRYSTAL_BREAK -> s.crystalBreaks++;
                        case ANCHOR -> s.anchors++;
                        case ARROW -> s.arrows++;
                        case ROD -> s.rods++;
                        case WIND_CHARGE -> s.winds++;
                        case COBWEB -> s.webs++;
                        case SHIELD_DISABLED -> s.shieldDisables++;
                        case MACE_SMASH -> s.maceSmashes++;
                        case DEATH -> {
                        }
                    }
                }
                case AttackEvent a -> {
                    switch (a.weaponOr()) {
                        case SWORD -> s.swordAttacks++;
                        case AXE -> s.axeAttacks++;
                        case MACE -> {
                            s.maceAttacks++;
                            if (a.outcome() == Outcome.HIT_CONFIRMED && a.flags() != null
                                    && a.flags().fallDistance() > ModeStats.MACE_SMASH_FALL) s.maceSmashes++;
                        }
                        default -> s.otherAttacks++;
                    }
                }
                default -> {
                }
            }
        }
        return s;
    }

    private static int total(KitEvent k) {
        int n = 0;
        for (int v : k.items().values()) n += v;
        return n;
    }

    public static Result detect(List<Event> events) {
        return detect(signals(events));
    }

    public static Result detect(Signals s) {
        double[] sc = new double[values().length];
        KitEvent k = s.kit;
        if (k != null) {
            int swords = k.countSuffix("_sword"), axes = k.countSuffix("_axe"), shields = k.count("shield");
            int crystals = k.count("end_crystal"), obsidian = k.count("obsidian"), anchors = k.count("respawn_anchor"),
                    glow = k.count("glowstone");
            int splash = k.count("splash_potion"), pearls = k.count("ender_pearl"), totems = k.count("totem_of_undying");
            int gapples = k.count("golden_apple") + k.count("enchanted_golden_apple");
            int bows = k.count("bow") + k.count("crossbow"), arrows = k.countSuffix("arrow");
            int buckets = k.count("water_bucket") + k.count("lava_bucket"), webs = k.count("cobweb");
            int mace = k.count("mace"), wind = k.count("wind_charge"), elytra = k.count("elytra");
            int netherite = k.countPrefix("netherite_"), blocks = k.countSuffix("_planks") + k.count("cobblestone");
            sc[SWORD.ordinal()] += swords > 0 ? 2 : 0;
            sc[AXE_SHIELD.ordinal()] += (shields > 0 ? 2 : 0) + (axes > 0 ? 2 : 0) + (shields > 0 && axes > 0 ? 2 : 0);
            sc[MACE.ordinal()] += (mace > 0 ? 5 : 0) + (wind > 0 ? 2 : 0) + (elytra > 0 && mace > 0 ? 2 : 0);
            sc[CRYSTAL.ordinal()] += (crystals > 0 ? 5 : 0) + (obsidian > 0 ? 2 : 0) + (anchors > 0 ? 2 : 0) + (glow > 0 ? 1 : 0);
            sc[POT.ordinal()] += (splash >= 4 ? 5 : splash > 0 ? 2 : 0) + (pearls > 0 && crystals == 0 ? 1 : 0);
            sc[UHC.ordinal()] += (buckets > 0 ? 2 : 0) + (webs > 0 ? 2 : 0) + (bows > 0 ? 1 : 0) + (gapples > 0 ? 1 : 0)
                    + (blocks > 0 ? 1 : 0) + (buckets > 0 && bows > 0 && gapples > 0 ? 2 : 0);
            sc[SMP.ordinal()] += (totems > 0 ? 2 : 0) + (pearls > 0 ? 1 : 0) + (gapples > 0 ? 1 : 0)
                    + (totems > 0 && netherite > 0 && crystals == 0 ? 2 : 0) + (shields > 0 && totems > 0 ? 1 : 0);
            sc[BOW.ordinal()] += bows > 0 && arrows > 0 && swords + axes + mace == 0 ? 5 : 0;
            if (crystals > 0) sc[SMP.ordinal()] -= 2;
            if (splash >= 4) sc[SMP.ordinal()] -= 1;
            if (mace > 0 || crystals > 0 || splash >= 4 || shields > 0 || buckets > 0) sc[SWORD.ordinal()] -= 1;
        }
        // Actions confirm (or reveal) the kit even without an inventory snapshot.
        sc[CRYSTAL.ordinal()] += Math.min(5, s.crystals + s.crystalBreaks + s.anchors * 2);
        sc[POT.ordinal()] += Math.min(5, s.pots);
        sc[MACE.ordinal()] += Math.min(4, s.maceSmashes * 2 + s.winds) + (s.maceAttacks > 0 ? 2 : 0);
        sc[AXE_SHIELD.ordinal()] += Math.min(4, s.shieldDisables * 2) + (s.axeAttacks > s.swordAttacks && s.axeAttacks > 2 ? 2 : 0);
        sc[UHC.ordinal()] += Math.min(3, s.webs + (s.arrows > 0 ? 1 : 0) + (s.gapples > 0 ? 1 : 0));
        sc[SMP.ordinal()] += Math.min(3, s.totems + (s.pearls > 0 ? 1 : 0));
        sc[BOW.ordinal()] += s.arrows >= 5 && s.attacks() < s.arrows ? 3 : 0;
        if (s.swordAttacks > 0 && s.swordAttacks >= s.attacks() * 0.8) sc[SWORD.ordinal()] += 2;

        List<Score> ranking = new ArrayList<>();
        for (GameMode m : values()) if (m != UNKNOWN && sc[m.ordinal()] > 0) ranking.add(new Score(m, sc[m.ordinal()]));
        ranking.sort(Comparator.comparingDouble(Score::score).reversed());
        if (ranking.isEmpty()) return new Result(UNKNOWN, Evidence.Confidence.none(), t("нет данных", "no data", "keine Daten"), ranking);

        double top = ranking.get(0).score(), second = ranking.size() > 1 ? ranking.get(1).score() : 0;
        boolean inv = k != null, acts = s.actions() > 0;
        Evidence ev = inv ? (acts ? Evidence.OBSERVED : Evidence.CALCULATED) : Evidence.ESTIMATED;
        // Lead: 0 when tied, 1 when the second has nothing. Strength: a score of 6+ is a clear kit signature.
        double lead = top <= 0 ? 0 : (top - second) / top, strength = Math.min(1, top / 6.0);
        int pct = (int) Math.round(ev.cap() * (0.35 + 0.35 * lead + 0.30 * strength));
        String source = inv && acts ? t("инвентарь + действия", "inventory + actions", "Inventar + Aktionen")
                : inv ? t("инвентарь", "inventory", "Inventar")
                : acts ? t("действия в бою", "actions in the fight", "Aktionen im Kampf")
                : t("только оружие ударов", "only the weapons of attacks", "nur Waffen der Angriffe");
        if (top < 2) return new Result(UNKNOWN, new Evidence.Confidence(ev, Math.min(pct, 40)), source, ranking);
        return new Result(ranking.get(0).mode(), new Evidence.Confidence(ev, pct), source, ranking);
    }
}
