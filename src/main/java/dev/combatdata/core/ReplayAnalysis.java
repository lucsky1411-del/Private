package dev.combatdata.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static dev.combatdata.core.Lang.t;

/**
 * What the 3D replay's analysis panel shows: every event as a line with its evidence, a summary of the current
 * round, and the running combo.
 */
public final class ReplayAnalysis {
    private ReplayAnalysis() {
    }

    public enum Kind { HIT, MISS, UNCONFIRMED, TAKEN, ACTION }

    /** One event: time, short text, detail lines for the selected one, evidence of the main value. */
    public record Item(long t, Kind kind, String text, List<String> details, Evidence evidence) {
    }

    public record RoundSummary(int index, int count, long from, long to, int hits, int attacks, int taken,
                               int maxCombo, double reachMean, int crits, int totemsYou, int totemsThem,
                               int pearlsYou, int pearlsThem, int potsYou, int potsThem, String result,
                               int head, int body, int legs, List<double[]> hitPoints) {
        public int zoned() {
            return head + body + legs;
        }

        public double accuracyPct() {
            return attacks == 0 ? Double.NaN : 100.0 * hits / attacks;
        }
    }

    /** A combo: your confirmed hits in a row until you take one or pause this long. */
    public static final long COMBO_GAP_MS = 2500;

    public static List<Item> items(Replay3D m) {
        List<Item> out = new ArrayList<>();
        for (AttackEvent a : m.attacks()) {
            Kind k = a.outcome() == Outcome.HIT_CONFIRMED ? Kind.HIT : a.outcome() == Outcome.MISS ? Kind.MISS : Kind.UNCONFIRMED;
            String what = switch (k) {
                case HIT -> t("ваш удар", "your hit", "dein Treffer");
                case MISS -> t("промах", "miss", "Fehlschlag");
                default -> t("удар без подтв.", "unconfirmed hit", "unbestätigter Treffer");
            };
            List<String> d = new ArrayList<>();
            if (Double.isFinite(a.reach())) d.add(t("Дистанция: ", "Reach: ", "Reichweite: ") + f2(a.reach()) + t(" бл. (рассчитано)", " bl. (calculated)", " Bl. (berechnet)"));
            String zone = BodyZone.describe(a);
            if (zone != null) d.add(t("Зона: ", "Zone: ", "Zone: ") + zone + t(" (рассчитано по хитбоксу)", " (calculated from the hitbox)", " (aus der Hitbox berechnet)"));
            if (Double.isFinite(a.aimTotalDeg())) d.add(t("Прицел мимо центра: ", "Aim off center: ", "Zielabweichung: ") + f1(a.aimTotalDeg()) + "°"
                    + (Double.isFinite(a.aimYawDeg()) ? " (" + t("гор. ", "hor. ", "hor. ") + signed1(a.aimYawDeg()) + "°)" : ""));
            d.add(t("Тип: ", "Type: ", "Art: ") + a.type().name().toLowerCase() + (a.flags() != null && a.flags().sprinting() ? ", sprint" : "")
                    + (a.flags() != null && !a.flags().onGround() ? t(", в воздухе", ", airborne", ", in der Luft") : ""));
            if (Float.isFinite(a.strength())) d.add(t("Заряд: ", "Charge: ", "Aufladung: ") + Math.round(a.strength() * 100) + "%");
            if (a.pingMs() > 0) d.add(t("Пинг: ", "Ping: ") + a.pingMs() + t(" мс", " ms"));
            if (a.outcome() == Outcome.MISS && Double.isNaN(a.rayDist())) d.add(t("Луч прицела мимо хитбокса", "Crosshair ray missed the hitbox", "Fadenkreuz-Strahl verfehlte die Hitbox"));
            else if (a.outOfRangeMiss(a.rangeOr(AttackEvent.DEFAULT_RANGE))) d.add(t("Луч попал, но дальше дальности", "Ray hit, but beyond range", "Strahl traf, aber außer Reichweite"));
            Evidence ev = k == Kind.UNCONFIRMED ? Evidence.ESTIMATED : Evidence.CALCULATED;
            BodyZone bz = BodyZone.of(a);
            out.add(new Item(a.t(), k, what + (Double.isFinite(a.reach()) ? " · " + f2(a.reach()) : "") + (a.type() == HitType.CRIT ? " · crit" : "")
                    + (k == Kind.HIT && bz != null ? " · " + bz.label() : ""), d, ev));
        }
        for (IncomingHitEvent h : m.incoming()) {
            List<String> d = new ArrayList<>();
            d.add(t("От: ", "From: ", "Von: ") + (h.attackerName() == null ? "?" : h.attackerName()));
            if (Double.isFinite(h.reach())) d.add(t("Его дистанция: ", "Their reach: ", "Seine Reichweite: ") + f2(h.reach()) + t(" бл. (рассчитано)", " bl. (calculated)", " Bl. (berechnet)"));
            d.add(h.groundedAtHit() ? t("Вы на земле", "You were on the ground", "Du warst am Boden") : t("Вы в воздухе", "You were in the air", "Du warst in der Luft"));
            if (Double.isFinite(h.kbAway())) d.add(t("Отлёт: ", "Knockback: ", "Rückstoß: ") + f2(h.kbAway()) + t(" бл.", " bl.", " Bl."));
            if (h.attackerCrit() == 1) d.add(t("Крит по вам (наблюдено)", "Crit on you (observed)", "Krit auf dich (beobachtet)"));
            out.add(new Item(h.t(), Kind.TAKEN, t("удар по вам", "hit on you", "Treffer auf dich") + (Double.isFinite(h.reach()) ? " · " + f2(h.reach()) : ""),
                    d, Evidence.OBSERVED));
        }
        for (ActionEvent a : m.actions()) {
            List<String> d = new ArrayList<>();
            d.add(t("Источник: ", "Source: ", "Quelle: ") + a.evidenceOr().label());
            if (a.item() != null) d.add(a.item().replace("minecraft:", ""));
            if (Double.isFinite(a.value()) && (a.action() == ActionEvent.Action.GAPPLE || a.action() == ActionEvent.Action.DRINK)) {
                d.add(t("Держал: ", "Held: ", "Gehalten: ") + f1(a.value() / 20.0) + t(" с", " s"));
            }
            String who = a.self() ? t("вы", "you", "du") : (a.whoName() == null ? "?" : a.whoName());
            out.add(new Item(a.t(), Kind.ACTION, who + ": " + a.action().label(), d, a.evidenceOr()));
        }
        out.sort(Comparator.comparingLong(Item::t));
        return out;
    }

    /** Start and end of the round that contains t (the whole replay when there are no rounds). */
    public static long[] roundBounds(Replay3D m, long t) {
        long from = m.start();
        for (ModeStats.Round r : m.rounds()) {
            if (t <= r.to()) return new long[]{from, r.to()};
            from = r.to();
        }
        return new long[]{from, m.end()};
    }

    public static RoundSummary round(Replay3D m, long t) {
        long[] b = roundBounds(m, t);
        int index = 0;
        for (ModeStats.Round r : m.rounds()) if (r.to() < t) index++;
        int count = m.rounds().size() + (m.rounds().isEmpty() || m.rounds().get(m.rounds().size() - 1).to() < m.end() ? 1 : 0);
        int hits = 0, attacks = 0, taken = 0, crits = 0, maxCombo = 0, combo = 0, head = 0, body = 0, legs = 0;
        List<double[]> points = new ArrayList<>();
        double reachSum = 0;
        int reachN = 0;
        List<Event> ev = new ArrayList<>();
        ev.addAll(m.attacks());
        ev.addAll(m.incoming());
        ev.sort(Comparator.comparingLong(Event::t));
        long lastHit = Long.MIN_VALUE / 2;
        for (Event e : ev) {
            if (e.t() < b[0] || e.t() > b[1]) continue;
            if (e instanceof AttackEvent a) {
                attacks++;
                if (a.outcome() != Outcome.HIT_CONFIRMED) continue;
                hits++;
                if (a.type() == HitType.CRIT) crits++;
                BodyZone z = BodyZone.of(a);
                if (z != null) {
                    switch (z) {
                        case HEAD -> head++;
                        case BODY -> body++;
                        case LEGS -> legs++;
                    }
                    points.add(new double[]{Double.isFinite(a.hitU()) ? a.hitU() : 0, a.hitV()});
                }
                if (Double.isFinite(a.reach())) { reachSum += a.reach(); reachN++; }
                combo = a.t() - lastHit <= COMBO_GAP_MS ? combo + 1 : 1;
                lastHit = a.t();
                maxCombo = Math.max(maxCombo, combo);
            } else {
                taken++;
                combo = 0;
            }
        }
        int ty = 0, tt = 0, py = 0, pt = 0, poy = 0, pot = 0;
        for (ActionEvent a : m.actions()) {
            if (a.t() < b[0] || a.t() > b[1]) continue;
            switch (a.action()) {
                case TOTEM_POP -> { if (a.self()) ty++; else tt++; }
                case PEARL -> { if (a.self()) py++; else pt++; }
                case SPLASH_POTION, DRINK -> { if (a.self()) poy++; else pot++; }
                default -> {
                }
            }
        }
        String result = null;
        for (ModeStats.Round r : m.rounds()) {
            if (r.to() == b[1]) result = (r.won() ? t("победа: ", "won: ", "gewonnen: ") : t("поражение: ", "lost: ", "verloren: ")) + r.endedBy();
        }
        return new RoundSummary(index + 1, count, b[0], b[1], hits, attacks, taken, maxCombo,
                reachN == 0 ? Double.NaN : reachSum / reachN, crits, ty, tt, py, pt, poy, pot, result, head, body, legs, points);
    }

    /** Your running combo at t: confirmed hits in a row this round without taking one, no pause over COMBO_GAP_MS. */
    public static int comboAt(Replay3D m, long t) {
        // A new round starts a new combo.
        long lastTaken = roundBounds(m, t)[0];
        for (IncomingHitEvent h : m.incoming()) if (h.t() <= t) lastTaken = Math.max(lastTaken, h.t() + 1);
        int combo = 0;
        long last = Long.MIN_VALUE / 2;
        for (AttackEvent a : m.attacks()) {
            if (a.t() > t || a.t() < lastTaken || a.outcome() != Outcome.HIT_CONFIRMED) continue;
            combo = a.t() - last <= COMBO_GAP_MS ? combo + 1 : 1;
            last = a.t();
        }
        return t - last <= COMBO_GAP_MS ? combo : 0;
    }

    /** Distance between two players' hitboxes at t (closest points, horizontal), NaN if one is missing. */
    public static double spacing(Replay3D m, UUID a, UUID b, long t) {
        PoseEvent.Pose p = m.poseAt(a, t), q = b == null ? null : m.poseAt(b, t);
        if (p == null || q == null) return Double.NaN;
        return Math.max(0, Math.hypot(p.x() - q.x(), p.z() - q.z()) - 0.6);
    }

    /** The other player closest to `who` at t. */
    public static UUID nearest(Replay3D m, UUID who, long t) {
        PoseEvent.Pose p = m.poseAt(who, t);
        if (p == null) return null;
        UUID best = null;
        double bd = Double.MAX_VALUE;
        for (UUID id : m.playersAt(t)) {
            if (id.equals(who)) continue;
            PoseEvent.Pose q = m.poseAt(id, t);
            if (q == null) continue;
            double d = Math.hypot(p.x() - q.x(), p.z() - q.z());
            if (d < bd) {
                bd = d;
                best = id;
            }
        }
        return best;
    }

    private static String f2(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private static String f1(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private static String signed1(double v) {
        return String.format(java.util.Locale.ROOT, "%+.1f", v);
    }
}
