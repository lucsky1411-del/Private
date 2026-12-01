package dev.combatdata.core;

import java.util.UUID;

/**
 * A game-mode action by us (self) or another player: pearls, potions, totems, crystals, mace smashes and so on.
 * who/whoName: the player who did it (for self, our own UUID). item: item or entity id when known.
 * value: action-specific number, NaN if none (mace: fall height in blocks; gapple/drink: use time in ticks).
 * evidence: how the client knows (see {@link Evidence}).
 */
public record ActionEvent(long t, int tick, Action action, boolean self, UUID who, String whoName, String item,
                          double value, Evidence evidence) implements Event {

    public enum Action {
        PEARL, SPLASH_POTION, DRINK, GAPPLE, TOTEM_POP, CRYSTAL_PLACE, CRYSTAL_BREAK, ANCHOR, SHIELD_DISABLED,
        MACE_SMASH, ARROW, ROD, WIND_CHARGE, COBWEB, DEATH;

        public static Action parse(String s) {
            if (s == null) return null;
            try {
                return valueOf(s);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        public String label() {
            return switch (this) {
                case PEARL -> Lang.t("Эндер-жемчуг", "Ender pearl", "Enderperle");
                case SPLASH_POTION -> Lang.t("Взрывное зелье", "Splash potion", "Wurftrank");
                case DRINK -> Lang.t("Выпито зелье", "Potion drunk", "Trank getrunken");
                case GAPPLE -> Lang.t("Золотое яблоко", "Golden apple", "Goldener Apfel");
                case TOTEM_POP -> Lang.t("Тотем сработал", "Totem pop", "Totem verbraucht");
                case CRYSTAL_PLACE -> Lang.t("Кристалл поставлен", "Crystal placed", "Kristall gesetzt");
                case CRYSTAL_BREAK -> Lang.t("Кристалл взорван", "Crystal hit", "Kristall gezündet");
                case ANCHOR -> Lang.t("Якорь возрождения", "Respawn anchor", "Seelenanker");
                case SHIELD_DISABLED -> Lang.t("Щит выбит", "Shield disabled", "Schild deaktiviert");
                case MACE_SMASH -> Lang.t("Удар булавой", "Mace smash", "Streitkolben-Smash");
                case ARROW -> Lang.t("Стрела", "Arrow", "Pfeil");
                case ROD -> Lang.t("Удочка", "Fishing rod", "Angel");
                case WIND_CHARGE -> Lang.t("Заряд ветра", "Wind charge", "Windkugel");
                case COBWEB -> Lang.t("Паутина", "Cobweb", "Spinnennetz");
                case DEATH -> Lang.t("Смерть", "Death", "Tod");
            };
        }

        /** Short label for the replay map and timeline. */
        public String shortLabel() {
            return switch (this) {
                case PEARL -> Lang.t("жемчуг", "pearl", "Perle");
                case SPLASH_POTION -> Lang.t("зелье", "pot", "Trank");
                case DRINK -> Lang.t("питьё", "drink", "Trinken");
                case GAPPLE -> Lang.t("яблоко", "gap", "Apfel");
                case TOTEM_POP -> Lang.t("тотем!", "totem!", "Totem!");
                case CRYSTAL_PLACE -> Lang.t("кристалл", "crystal", "Kristall");
                case CRYSTAL_BREAK -> Lang.t("взрыв", "boom", "Zündung");
                case ANCHOR -> Lang.t("якорь", "anchor", "Anker");
                case SHIELD_DISABLED -> Lang.t("щит выбит", "shield off", "Schild weg");
                case MACE_SMASH -> "smash";
                case ARROW -> Lang.t("стрела", "arrow", "Pfeil");
                case ROD -> Lang.t("удочка", "rod", "Angel");
                case WIND_CHARGE -> Lang.t("ветер", "wind", "Wind");
                case COBWEB -> Lang.t("паутина", "web", "Netz");
                case DEATH -> Lang.t("смерть", "death", "Tod");
            };
        }
    }

    @Override
    public Event withT(long newT) {
        return new ActionEvent(newT, tick, action, self, who, whoName, item, value, evidence);
    }

    public Evidence evidenceOr() {
        return evidence != null ? evidence : Evidence.OBSERVED;
    }
}
