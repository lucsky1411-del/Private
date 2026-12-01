package dev.combatdata.core;

import static dev.combatdata.core.Lang.t;

/**
 * Where on the opponent's body a hit landed, from the hit point on their hitbox (hitV: 0 feet .. 1 top,
 * hitU: -1 left .. 1 right from the attacker's view). The split follows the player model: legs up to 0.75 blocks,
 * body up to 1.5, head above (of 1.8). The hitbox is a box, so this is calculated, not the model part that was hit.
 */
public enum BodyZone {
    HEAD, BODY, LEGS;

    public static final double LEGS_TOP = 0.75 / 1.8, BODY_TOP = 1.5 / 1.8;

    public static BodyZone of(double hitV) {
        if (!Double.isFinite(hitV)) return null;
        return hitV >= BODY_TOP ? HEAD : hitV >= LEGS_TOP ? BODY : LEGS;
    }

    public static BodyZone of(AttackEvent a) {
        return a.outcome() == Outcome.MISS ? null : of(a.hitV());
    }

    public String label() {
        return switch (this) {
            case HEAD -> t("голова", "head", "Kopf");
            case BODY -> t("корпус", "body", "Körper");
            case LEGS -> t("ноги", "legs", "Beine");
        };
    }

    /** Left / center / right third from the attacker's view; null when unknown. */
    public static String side(double hitU) {
        if (!Double.isFinite(hitU)) return null;
        return hitU < -1 / 3.0 ? t("слева", "left", "links") : hitU > 1 / 3.0 ? t("справа", "right", "rechts") : t("по центру", "center", "Mitte");
    }

    public static String describe(AttackEvent a) {
        BodyZone z = of(a);
        if (z == null) return null;
        String s = side(a.hitU());
        return z.label() + (s == null ? "" : ", " + s);
    }
}
