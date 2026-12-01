package dev.combatdata.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.combatdata.core.Lang.t;

/**
 * Game-mode metrics for every kit, each with its evidence and confidence. Values are split into "you" and "them"
 * (the opponents) so pearls, pots or totems are comparable. Only metrics that apply to the recognised mode
 * (or that actually happened) are listed.
 */
public final class ModeStats {
    private ModeStats() {
    }

    /** One line: label, your value, their value (null when it does not apply), evidence of each side. */
    public record Metric(String label, String you, Evidence.Confidence youConf, String them, Evidence.Confidence themConf,
                         String help) {
    }

    public record Group(String title, List<Metric> metrics) {
    }

    public record Result(GameMode.Result mode, List<Group> groups, List<Round> rounds) {
    }

    /** A round ends with an observed death (ours or theirs). */
    public record Round(long from, long to, String endedBy, boolean won, Evidence evidence) {
    }

    private static final class Side {
        int pearls, pots, drinks, gapples, totems, crystals, crystalBreaks, anchors, arrows, rods, winds, webs,
                shieldDisables, deaths;
        Evidence pearlsEv, potsEv, gapplesEv, totemsEv, crystalsEv, shieldEv, deathsEv, arrowsEv;
        double gappleTicks;
        int gappleSamples;

        static Evidence worst(Evidence cur, Evidence e) {
            return cur == null ? e : cur.weakest(e);
        }

        void add(ActionEvent a) {
            Evidence e = a.evidenceOr();
            switch (a.action()) {
                case PEARL -> { pearls++; pearlsEv = worst(pearlsEv, e); }
                case SPLASH_POTION -> { pots++; potsEv = worst(potsEv, e); }
                case DRINK -> { drinks++; potsEv = worst(potsEv, e); }
                case GAPPLE -> {
                    gapples++;
                    gapplesEv = worst(gapplesEv, e);
                    if (Double.isFinite(a.value())) { gappleTicks += a.value(); gappleSamples++; }
                }
                case TOTEM_POP -> { totems++; totemsEv = worst(totemsEv, e); }
                case CRYSTAL_PLACE -> { crystals++; crystalsEv = worst(crystalsEv, e); }
                case CRYSTAL_BREAK -> { crystalBreaks++; crystalsEv = worst(crystalsEv, e); }
                case ANCHOR -> { anchors++; crystalsEv = worst(crystalsEv, e); }
                case ARROW -> { arrows++; arrowsEv = worst(arrowsEv, e); }
                case ROD -> rods++;
                case WIND_CHARGE -> winds++;
                case COBWEB -> webs++;
                case SHIELD_DISABLED -> { shieldDisables++; shieldEv = worst(shieldEv, e); }
                case DEATH -> { deaths++; deathsEv = worst(deathsEv, e); }
                case MACE_SMASH -> {
                }
            }
        }
    }

    public static Result compute(List<Event> events, UUID self) {
        GameMode.Result mode = GameMode.detect(events);
        Side you = new Side(), them = new Side();
        boolean captured = false;
        int maceHits = 0, maceSmashes = 0, axeHits = 0;
        double maceMaxFall = 0, maceFallSum = 0;
        int splashHitsNear = 0;
        for (Event e : events) {
            if (e instanceof ActionEvent a) {
                captured = true;
                (a.self() ? you : them).add(a);
            } else if (e instanceof KitEvent) {
                captured = true;
            } else if (e instanceof AttackEvent a && a.outcome() == Outcome.HIT_CONFIRMED) {
                if (a.weaponOr() == Weapon.MACE) {
                    maceHits++;
                    double fall = a.flags() == null ? Double.NaN : a.flags().fallDistance();
                    if (Double.isFinite(fall) && fall > MACE_SMASH_FALL) {
                        maceSmashes++;
                        maceFallSum += fall;
                        maceMaxFall = Math.max(maceMaxFall, fall);
                    }
                } else if (a.weaponOr() == Weapon.AXE) axeHits++;
            }
        }
        List<Round> rounds = rounds(events);
        List<Group> groups = new ArrayList<>();
        if (!captured) {
            groups.add(new Group(t("Действия режима", "Mode actions", "Modus-Aktionen"), List.of(new Metric(
                    t("Не записано (запись старой версии)", "Not recorded (older recording)", "Nicht aufgenommen (ältere Aufnahme)"),
                    "—", Evidence.Confidence.none(), null, null, null))));
            return new Result(mode, groups, rounds);
        }
        GameMode m = mode.mode();
        Evidence.Confidence obs = Evidence.Confidence.count(Evidence.OBSERVED);

        List<Metric> general = new ArrayList<>();
        if (!rounds.isEmpty()) {
            int won = 0;
            for (Round r : rounds) if (r.won()) won++;
            general.add(new Metric(t("Раунды (победы)", "Rounds (won)", "Runden (gewonnen)"), rounds.size() + " (" + won + ")",
                    obs, null, null, t("Раунд заканчивается смертью одного из игроков.", "A round ends with a player's death.",
                    "Eine Runde endet mit dem Tod eines Spielers.")));
        }
        if (you.deaths + them.deaths > 0) general.add(pair(t("Смерти", "Deaths", "Tode"), you.deaths, you.deathsEv, them.deaths, them.deathsEv));
        if (you.totems + them.totems > 0 || m == GameMode.CRYSTAL || m == GameMode.SMP || m == GameMode.MACE) {
            general.add(pair(t("Тотемы сработали", "Totem pops", "Totems verbraucht"), you.totems, you.totemsEv, them.totems, them.totemsEv));
        }
        if (you.pearls + them.pearls > 0 || m == GameMode.POT || m == GameMode.SMP || m == GameMode.CRYSTAL) {
            general.add(pair(t("Эндер-жемчуг", "Ender pearls", "Enderperlen"), you.pearls, you.pearlsEv, them.pearls, them.pearlsEv));
        }
        if (you.gapples + them.gapples > 0 || m == GameMode.UHC || m == GameMode.SMP) {
            general.add(pair(t("Золотые яблоки", "Golden apples", "Goldene Äpfel"), you.gapples, you.gapplesEv, them.gapples, them.gapplesEv));
        }
        if (!general.isEmpty()) groups.add(new Group(t("Общее", "General", "Allgemein"), general));

        List<Metric> mm = new ArrayList<>();
        switch (m) {
            case POT -> {
                mm.add(pair(t("Взрывные зелья", "Splash potions", "Wurftränke"), you.pots, you.potsEv, them.pots, them.potsEv));
                if (you.drinks + them.drinks > 0) mm.add(pair(t("Выпито зелий", "Potions drunk", "Tränke getrunken"), you.drinks, you.potsEv, them.drinks, them.potsEv));
                int roundsN = Math.max(1, rounds.size());
                mm.add(new Metric(t("Зелий за раунд (вы)", "Pots per round (you)", "Tränke pro Runde (du)"), Fmt0.num(you.pots / (double) roundsN, 1),
                        Evidence.Confidence.of(Evidence.CALCULATED, rounds.size(), 3), null, null,
                        t("Меньше зелий за раунд при той же победе = экономнее.", "Fewer pots per round for the same result = more efficient.",
                                "Weniger Tränke pro Runde bei gleichem Ergebnis = sparsamer.")));
            }
            case CRYSTAL -> {
                mm.add(pair(t("Кристаллы поставлены", "Crystals placed", "Kristalle gesetzt"), you.crystals, you.crystalsEv, them.crystals, them.crystalsEv));
                mm.add(pair(t("Кристаллы взорваны", "Crystals hit", "Kristalle gezündet"), you.crystalBreaks, you.crystalsEv, them.crystalBreaks, them.crystalsEv));
                if (you.anchors + them.anchors > 0) mm.add(pair(t("Якоря", "Anchors", "Anker"), you.anchors, you.crystalsEv, them.anchors, them.crystalsEv));
                if (you.crystals > 0) {
                    mm.add(new Metric(t("Взрыв / поставлен (вы)", "Hit / placed (you)", "Gezündet / gesetzt (du)"),
                            Fmt0.pct(100.0 * you.crystalBreaks / you.crystals), Evidence.Confidence.of(Evidence.CALCULATED, you.crystals, 10), null, null,
                            t("Доля своих кристаллов, которые вы взорвали.", "Share of your crystals that you hit.", "Anteil deiner Kristalle, die du gezündet hast.")));
                }
            }
            case MACE -> {
                mm.add(new Metric(t("Удары булавой", "Mace hits", "Streitkolben-Treffer"), String.valueOf(maceHits), obs, null, null, null));
                mm.add(new Metric(t("Smash (падение > 1.5 бл.)", "Smashes (fall > 1.5 bl.)", "Smashes (Fall > 1,5 Bl.)"), String.valueOf(maceSmashes),
                        Evidence.Confidence.count(Evidence.CALCULATED), null, null,
                        t("Из высоты падения в момент удара.", "From the fall height at the moment of the hit.", "Aus der Fallhöhe im Moment des Treffers.")));
                if (maceSmashes > 0) {
                    mm.add(new Metric(t("Средняя / макс. высота", "Mean / max height", "Ø / max. Höhe"),
                            Fmt0.num(maceFallSum / maceSmashes, 1) + " / " + Fmt0.num(maceMaxFall, 1) + t(" бл.", " bl.", " Bl."),
                            Evidence.Confidence.of(Evidence.CALCULATED, maceSmashes, 5), null, null, null));
                }
                mm.add(pair(t("Заряды ветра", "Wind charges", "Windkugeln"), you.winds, Evidence.OBSERVED, them.winds, Evidence.OBSERVED));
            }
            case AXE_SHIELD -> {
                mm.add(new Metric(t("Попадания топором", "Axe hits", "Axt-Treffer"), String.valueOf(axeHits), obs, null, null, null));
                mm.add(pair(t("Щит выбит", "Shields disabled", "Schilde deaktiviert"), you.shieldDisables, you.shieldEv, them.shieldDisables, them.shieldEv));
            }
            case UHC -> {
                mm.add(pair(t("Стрелы", "Arrows", "Pfeile"), you.arrows, you.arrowsEv, them.arrows, them.arrowsEv));
                mm.add(pair(t("Удочка", "Rod casts", "Angelwürfe"), you.rods, Evidence.OBSERVED, them.rods, Evidence.OBSERVED));
                if (you.webs > 0) mm.add(new Metric(t("Паутина", "Cobwebs", "Spinnennetze"), String.valueOf(you.webs), obs, null, null, null));
            }
            case BOW -> mm.add(pair(t("Стрелы", "Arrows", "Pfeile"), you.arrows, you.arrowsEv, them.arrows, them.arrowsEv));
            case SMP -> {
                if (you.shieldDisables + them.shieldDisables > 0) mm.add(pair(t("Щит выбит", "Shields disabled", "Schilde deaktiviert"), you.shieldDisables, you.shieldEv, them.shieldDisables, them.shieldEv));
                if (you.pots + them.pots > 0) mm.add(pair(t("Взрывные зелья", "Splash potions", "Wurftränke"), you.pots, you.potsEv, them.pots, them.potsEv));
                if (you.crystals + them.crystals > 0) mm.add(pair(t("Кристаллы", "Crystals", "Kristalle"), you.crystals, you.crystalsEv, them.crystals, them.crystalsEv));
            }
            default -> {
            }
        }
        if (you.gappleSamples > 0) {
            mm.add(new Metric(t("Время еды яблока (вы)", "Gapple eat time (you)", "Ess-Zeit Apfel (du)"),
                    Fmt0.num(you.gappleTicks / you.gappleSamples / 20.0, 2) + t(" с", " s"), Evidence.Confidence.of(Evidence.OBSERVED, you.gappleSamples, 3),
                    null, null, null));
        }
        if (!mm.isEmpty()) groups.add(new Group(m.label(), mm));
        return new Result(mode, groups, rounds);
    }

    /** Fall distance above which a mace hit counts as a smash (vanilla bonus damage starts at 1.5). */
    public static final double MACE_SMASH_FALL = 1.5;

    private static Metric pair(String label, int you, Evidence youEv, int them, Evidence themEv) {
        // A side with no events is still a full count of zero: capture was on and saw nothing.
        Evidence.Confidence yc = Evidence.Confidence.count(youEv == null ? Evidence.OBSERVED : youEv);
        Evidence.Confidence tc = Evidence.Confidence.count(themEv == null ? Evidence.OBSERVED : themEv);
        return new Metric(label, String.valueOf(you), yc, String.valueOf(them), tc, null);
    }

    /** Rounds split at every observed death; the round is won when the other player died. */
    public static List<Round> rounds(List<Event> events) {
        List<Round> out = new ArrayList<>();
        long start = -1;
        for (Event e : events) {
            if (start < 0 && (e instanceof AttackEvent || e instanceof IncomingHitEvent || e instanceof ActionEvent)) start = e.t();
            if (e instanceof ActionEvent a && a.action() == ActionEvent.Action.DEATH) {
                if (start < 0) start = a.t();
                out.add(new Round(start, a.t(), a.self() ? t("вы погибли", "you died", "du bist gestorben")
                        : (a.whoName() == null ? "?" : a.whoName()) + t(" погиб", " died", " ist gestorben"), !a.self(), a.evidenceOr()));
                start = -1;
            }
        }
        return out;
    }

    /** Tiny formatting helpers so the core stays free of UI classes. */
    static final class Fmt0 {
        static String num(double v, int digits) {
            if (!Double.isFinite(v)) return "—";
            return String.format(java.util.Locale.ROOT, "%." + digits + "f", v);
        }

        static String pct(double v) {
            return Double.isFinite(v) ? Math.round(v) + "%" : "—";
        }
    }
}
