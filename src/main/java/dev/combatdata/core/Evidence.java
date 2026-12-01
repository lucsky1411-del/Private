package dev.combatdata.core;

import static dev.combatdata.core.Lang.t;

/**
 * Where a number comes from. Every value on the mode and replay pages carries one, so a measured value is never shown
 * the same way as a guess.
 * OBSERVED: the game told the client directly (a packet, our own input, our inventory).
 * CALCULATED: derived from observed values with exact geometry or rules (reach from positions, mace fall height).
 * ESTIMATED: a model fills a gap (another player's eating from how long they held the item).
 * NOT_OBSERVED: the client never saw it (not recorded, out of view, older recording).
 */
public enum Evidence {
    OBSERVED, CALCULATED, ESTIMATED, NOT_OBSERVED;

    /** Highest confidence this kind of source can reach, in percent. */
    public int cap() {
        return switch (this) {
            case OBSERVED -> 100;
            case CALCULATED -> 92;
            case ESTIMATED -> 65;
            case NOT_OBSERVED -> 0;
        };
    }

    public String label() {
        return switch (this) {
            case OBSERVED -> t("наблюдено", "observed", "beobachtet");
            case CALCULATED -> t("рассчитано", "calculated", "berechnet");
            case ESTIMATED -> t("оценка", "estimated", "geschätzt");
            case NOT_OBSERVED -> t("не видно", "not observed", "nicht beobachtet");
        };
    }

    /** One-letter tag for tight spots (timeline, map labels). */
    public String tag() {
        return switch (this) {
            case OBSERVED -> t("Н", "O", "B");
            case CALCULATED -> t("Р", "C", "R");
            case ESTIMATED -> "~";
            case NOT_OBSERVED -> "–";
        };
    }

    /** The weaker of two sources: a value is only as good as its worst input. */
    public Evidence weakest(Evidence o) {
        return o == null ? this : ordinal() >= o.ordinal() ? this : o;
    }

    public static Evidence parse(String s) {
        if (s == null) return null;
        try {
            return valueOf(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Evidence plus how sure we are. pct grows with the number of samples up to the cap of the source:
     * one observed sample is already a fact for a count (a totem pop), but a rate needs several.
     */
    public record Confidence(Evidence evidence, int pct) {
        public static final int FULL = 90, HIGH = 75, MEDIUM = 50;

        public static Confidence of(Evidence e, int samples, int needed) {
            if (e == null || e == NOT_OBSERVED || samples <= 0) return new Confidence(e == null ? NOT_OBSERVED : e, 0);
            double enough = needed <= 1 ? 1 : Math.min(1, samples / (double) needed);
            return new Confidence(e, (int) Math.round(e.cap() * (0.45 + 0.55 * enough)));
        }

        /** A count of observed events is exact: full confidence even when it is zero, as long as capture was on. */
        public static Confidence count(Evidence e) {
            return new Confidence(e, e.cap());
        }

        public static Confidence none() {
            return new Confidence(NOT_OBSERVED, 0);
        }

        public Level level() {
            if (evidence == NOT_OBSERVED || pct <= 0) return Level.NONE;
            if (pct >= FULL) return Level.FULL;
            if (pct >= HIGH) return Level.HIGH;
            if (pct >= MEDIUM) return Level.MEDIUM;
            return Level.LOW;
        }

        public String text() {
            return level() == Level.NONE ? evidence.label() : evidence.label() + " · " + level().label() + " " + pct + "%";
        }
    }

    public enum Level {
        FULL, HIGH, MEDIUM, LOW, NONE;

        public String label() {
            return switch (this) {
                case FULL -> t("полная уверенность", "full confidence", "volle Konfidenz");
                case HIGH -> t("высокая", "high", "hoch");
                case MEDIUM -> t("средняя", "medium", "mittel");
                case LOW -> t("низкая", "low", "niedrig");
                case NONE -> t("нет данных", "no data", "keine Daten");
            };
        }
    }
}
