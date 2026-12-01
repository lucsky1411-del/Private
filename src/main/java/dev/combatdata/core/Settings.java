package dev.combatdata.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unknown or invalid values fall back to defaults, so the file can be edited by hand. */
public final class Settings {
    public static final int MIN_BUFFER_MINUTES = 1, MAX_BUFFER_MINUTES = 120;
    public static final double DEFAULT_HUD_X = 0.01, DEFAULT_HUD_Y = 0.02;
    public static final double MIN_HUD_SCALE = 0.5, MAX_HUD_SCALE = 2.0;

    public int bufferMinutes = 10;
    public boolean hudVisible = true;
    /** Position as a fraction of free screen space: 0 = left/top, 1 = right/bottom. */
    public double hudX = DEFAULT_HUD_X, hudY = DEFAULT_HUD_Y;
    public double hudScale = 1.0;
    public static final int HUD_FULL = 0, HUD_TIME = 1, HUD_DOT = 2;
    public static final int HUD_COLOR_STATE = 0, HUD_COLOR_WHITE = 1, HUD_COLOR_GREY = 2;
    public int hudBgOpacity = 60;
    public int hudFormat = HUD_FULL, hudTextColor = HUD_COLOR_STATE;
    public boolean hudShowDot = true, hudBlink = true, hudShadow = false, hudHideWhenPaused = false;
    public boolean debugLog = false;
    public boolean autoSave = false;
    /**
     * Save the whole buffer by itself: 0 off, 1 when leaving a server or the game, 5/10/20/30 = also every that many
     * minutes. Unlike the fight autosave it does not need a fight of minimum size, only some combat in the buffer.
     */
    public int bufferAutoSave = 0;
    public static final int[] BUFFER_SAVE_STEPS = {0, 1, 5, 10, 20, 30};
    public boolean clearOnServerChange = false;
    public int jrLowerMs = 0, jrUpperMs = 80, jrPreMs = 200, jrPostMs = 200;
    public boolean jrExcludeHeld = false;
    public boolean jrSeparateFlyOut = true;
    /** Position interpolation delay on the opponent's client, ms (3 block hit). */
    public int interpMs = ThreeBlockHit.DEFAULT_INTERP_MS;
    public int storageLimitMb = 0, autoDeleteDays = 0;
    public boolean soundOnSave = true;
    public int soundVolume = 50;
    public int language = Lang.AUTO;
    public static final int MIN_PING_LIMIT = 50, MAX_PING_LIMIT = 1000, MAX_FIGHT_HITS = 50;
    public boolean statSwordOnly = true, statHandNoTrade = true, statNoTeammates = true;
    public boolean statNoNpc = false, statHighPing = false;
    public int statPingLimitMs = 150, statMinFightHits = 3;
    public int tradeGapMs = (int) Trades.DEFAULT_GAP_MS;
    public boolean tradeByWeight = false;
    public boolean recordPositions = true;
    /** Game-mode actions (pearls, potions, totems, crystals...) and inventory snapshots for mode detection. */
    public boolean recordActions = true;
    /** 3D replay overlay elements the player switched off (names of Replay3DScreen.Layer). */
    public java.util.List<String> replayHidden = new java.util.ArrayList<>(java.util.List.of("INVENTORY"));
    /** 3D replay overlay layout: "NAME:x:y:scale" with x/y as fractions of the screen; empty = default places. */
    public java.util.List<String> replayLayout = new java.util.ArrayList<>();
    public boolean recordInput = true, recordKnockback = true, recordTaken = true;
    public static final int REC_FULL = 0, REC_LITE = 1, REC_CUSTOM = 2;
    public boolean fightSummary = true;
    /** Jump reset training: counter on screen and sound on every jump. */
    public boolean jrTraining = false;
    /** Simple view hides detail numbers and charts; expert shows everything. */
    public boolean expertMode = false;
    /** Menu style: Themes.STYLE_CLASSIC, STYLE_JAVA or STYLE_NORISK. */
    public int uiStyle = Themes.STYLE_JAVA;
    /** Main navigation: NAV_LIST (icon + name in a list), NAV_ICONS (slim icon bar), NAV_TOP (tabs on top), NAV_TILES (big tiles). */
    public static final int NAV_LIST = 0, NAV_ICONS = 1, NAV_TOP = 2, NAV_TILES = 3, NAV_COUNT = 4;
    public int navStyle = NAV_LIST;
    /** Custom design (style "Custom"): corner radius 0..8, window/panel opacity 10..100%, widget look, extras. */
    public int dsRadius = 3, dsWindowAlpha = 100, dsPanelAlpha = 100, dsWidgets = Themes.WIDGETS_CLASSIC;
    public boolean dsShadow = false, dsCaps = false, dsBorders = false, dsLabels = true;
    /** The first-start setup has been shown. */
    public boolean setupDone = false;
    /** Overall report: every N sessions; a session is a play day or one recording. lastReport: last milestone shown. */
    public int reportStep = 5;
    public boolean reportByDay = true;
    public int lastReport = 0;
    /** Training goals as "SKILL:target,..." and what was already announced (goals reached, badges). */
    public String goals = "";
    public String announced = "";
    public boolean fsTitle = true, fsHits = true, fsJr = true, fsCombo = true, fsTrades = true, fsReach = false,
            fsThreeBlock = false, fsTaken = false, fsColors = true;
    public int fsLayout = FightSummary.LAYOUT_TWO_LINES, fsBgOpacity = 63, fsDelaySec = 10, fsShowSec = 5;
    public double fsScale = 1.0;
    public boolean fsNearRec = true;
    public double fsX = DEFAULT_HUD_X, fsY = 0.08;
    public String theme = "java";
    public List<ThemeSpec> customThemes = new ArrayList<>();
    /** Changed from its own menu tab right away, so it is not part of the Apply/Cancel draft. */
    public IndicatorConfig indicators = new IndicatorConfig();

    public int notRecordedMask() {
        int m = 0;
        if (!recordPositions) m |= Features.POSITIONS;
        if (!recordInput) m |= Features.INPUT;
        if (!recordKnockback) m |= Features.KNOCKBACK;
        if (!recordTaken) m |= Features.TAKEN;
        return m;
    }

    public Map<String, Object> designMap() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("r", dsRadius);
        d.put("wa", dsWindowAlpha);
        d.put("pa", dsPanelAlpha);
        d.put("wd", dsWidgets);
        d.put("sh", dsShadow);
        d.put("caps", dsCaps);
        d.put("bd", dsBorders);
        d.put("lb", dsLabels);
        return d;
    }

    public void readDesign(Object o) {
        if (!(o instanceof Map<?, ?> d)) return;
        if (d.get("r") instanceof Number n) dsRadius = n.intValue();
        if (d.get("wa") instanceof Number n) dsWindowAlpha = n.intValue();
        if (d.get("pa") instanceof Number n) dsPanelAlpha = n.intValue();
        if (d.get("wd") instanceof Number n) dsWidgets = n.intValue();
        if (d.get("sh") instanceof Boolean b) dsShadow = b;
        if (d.get("caps") instanceof Boolean b) dsCaps = b;
        if (d.get("bd") instanceof Boolean b) dsBorders = b;
        if (d.get("lb") instanceof Boolean b) dsLabels = b;
    }

    /** Starts the custom design from one of the built-in styles, so you tweak instead of starting from zero. */
    public void designFrom(int style) {
        switch (style) {
            case Themes.STYLE_JAVA -> {
                dsRadius = 0; dsWindowAlpha = 78; dsPanelAlpha = 70; dsWidgets = Themes.WIDGETS_JAVA;
                dsShadow = true; dsCaps = false; dsBorders = true;
            }
            case Themes.STYLE_NORISK -> {
                dsRadius = 0; dsWindowAlpha = 70; dsPanelAlpha = 55; dsWidgets = Themes.WIDGETS_FLAT;
                dsShadow = true; dsCaps = true; dsBorders = true;
            }
            default -> {
                dsRadius = 3; dsWindowAlpha = 100; dsPanelAlpha = 100; dsWidgets = Themes.WIDGETS_CLASSIC;
                dsShadow = false; dsCaps = false; dsBorders = false;
            }
        }
        dsLabels = true;
    }

    /** Design code to share: the colors (theme code) plus the shape settings. */
    public String designCode() {
        StringBuilder b = new StringBuilder("cddesign1;");
        b.append(dsRadius).append(';').append(dsWindowAlpha).append(';').append(dsPanelAlpha).append(';').append(dsWidgets).append(';')
                .append(dsShadow ? 1 : 0).append(dsCaps ? 1 : 0).append(dsBorders ? 1 : 0).append(dsLabels ? 1 : 0).append(';')
                .append(Themes.toCode(themeSpec()));
        return b.toString();
    }

    /** Reads a design code into the custom design; returns the theme it carried (to add to custom themes), or null. */
    public ThemeSpec applyDesignCode(String code) {
        if (code == null) return null;
        code = code.trim();
        if (!code.startsWith("cddesign1;")) return null;
        String[] p = code.split(";", 6);
        if (p.length < 6) return null;
        try {
            int r = Integer.parseInt(p[1]), wa = Integer.parseInt(p[2]), pa = Integer.parseInt(p[3]), wd = Integer.parseInt(p[4]);
            int cut = p[5].indexOf(';');
            if (cut < 0) return null;
            ThemeSpec t = Themes.fromCode(p[5].substring(cut + 1));
            String flags = p[5].substring(0, cut);
            if (t == null || flags.length() != 4) return null;
            dsRadius = r; dsWindowAlpha = wa; dsPanelAlpha = pa; dsWidgets = wd;
            dsShadow = flags.charAt(0) == '1'; dsCaps = flags.charAt(1) == '1'; dsBorders = flags.charAt(2) == '1'; dsLabels = flags.charAt(3) == '1';
            uiStyle = Themes.STYLE_CUSTOM;
            clamp();
            return t;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static final int PRESET_SIMPLE = 0, PRESET_TRAINING = 1, PRESET_RECORD_ONLY = 2;

    /**
     * Sets the handful of switches that decide how much the mod shows. Everything else (filters, colors, windows)
     * is kept. Indicators are part of it because they are the most visible thing on screen.
     */
    public void applyPreset(int preset) {
        setRecordMode(REC_FULL);
        switch (preset) {
            case PRESET_TRAINING -> {
                expertMode = true;
                indicators.enabled = true;
                hudVisible = true;
                fightSummary = true;
                autoSave = true;
                soundOnSave = true;
            }
            case PRESET_RECORD_ONLY -> {
                expertMode = false;
                indicators.enabled = false;
                hudVisible = false;
                fightSummary = false;
                autoSave = true;
                soundOnSave = false;
            }
            default -> {
                expertMode = false;
                indicators.enabled = false;
                hudVisible = true;
                fightSummary = true;
                autoSave = false;
                soundOnSave = true;
            }
        }
    }

    public int recordMode() {
        int m = notRecordedMask();
        return m == 0 ? REC_FULL : m == Features.LITE ? REC_LITE : REC_CUSTOM;
    }

    public void setRecordMode(int mode) {
        if (mode == REC_CUSTOM) return;
        int m = mode == REC_LITE ? Features.LITE : 0;
        recordPositions = (m & Features.POSITIONS) == 0;
        recordInput = (m & Features.INPUT) == 0;
        recordKnockback = (m & Features.KNOCKBACK) == 0;
        recordTaken = (m & Features.TAKEN) == 0;
    }

    public FightSummary.Style fightStyle() {
        return new FightSummary.Style(fsTitle, fsHits, fsJr, fsCombo, fsTrades, fsReach, fsThreeBlock, fsTaken, fsLayout, fsColors);
    }

    public ThemeSpec themeSpec() {
        return Themes.find(theme, customThemes);
    }

    public Trades.Params tradeParams() {
        return new Trades.Params(tradeGapMs, tradeByWeight);
    }

    public long capacityMs() {
        return bufferMinutes * 60_000L;
    }

    public Settings clamp() {
        bufferMinutes = Math.max(MIN_BUFFER_MINUTES, Math.min(MAX_BUFFER_MINUTES, bufferMinutes));
        hudX = unit(hudX, DEFAULT_HUD_X);
        hudY = unit(hudY, DEFAULT_HUD_Y);
        hudScale = Double.isFinite(hudScale) ? Math.max(MIN_HUD_SCALE, Math.min(MAX_HUD_SCALE, hudScale)) : 1.0;
        jrLowerMs = Math.max(-100, Math.min(200, jrLowerMs));
        jrUpperMs = Math.max(jrLowerMs, Math.min(300, jrUpperMs));
        jrPreMs = Math.max(50, Math.min(500, jrPreMs));
        jrPostMs = Math.max(50, Math.min(500, jrPostMs));
        interpMs = Math.max(0, Math.min(300, interpMs));
        hudBgOpacity = Math.max(0, Math.min(100, hudBgOpacity));
        hudFormat = hudFormat >= HUD_FULL && hudFormat <= HUD_DOT ? hudFormat : HUD_FULL;
        hudTextColor = hudTextColor >= HUD_COLOR_STATE && hudTextColor <= HUD_COLOR_GREY ? hudTextColor : HUD_COLOR_STATE;
        storageLimitMb = Math.max(0, Math.min(100_000, storageLimitMb));
        autoDeleteDays = Math.max(0, Math.min(3650, autoDeleteDays));
        soundVolume = Math.max(0, Math.min(100, soundVolume));
        language = language >= Lang.AUTO && language <= Lang.DE ? language : Lang.AUTO;
        uiStyle = uiStyle >= Themes.STYLE_CLASSIC && uiStyle < Themes.STYLE_COUNT ? uiStyle : Themes.STYLE_JAVA;
        navStyle = navStyle >= 0 && navStyle < NAV_COUNT ? navStyle : NAV_LIST;
        dsRadius = Math.max(0, Math.min(8, dsRadius));
        dsWindowAlpha = Math.max(10, Math.min(100, dsWindowAlpha));
        dsPanelAlpha = Math.max(10, Math.min(100, dsPanelAlpha));
        dsWidgets = dsWidgets >= Themes.WIDGETS_CLASSIC && dsWidgets <= Themes.WIDGETS_FLAT ? dsWidgets : Themes.WIDGETS_CLASSIC;
        reportStep = Math.max(2, Math.min(100, reportStep));
        if (java.util.Arrays.stream(BUFFER_SAVE_STEPS).noneMatch(v -> v == bufferAutoSave)) bufferAutoSave = 0;
        lastReport = Math.max(0, lastReport);
        statPingLimitMs = Math.max(MIN_PING_LIMIT, Math.min(MAX_PING_LIMIT, statPingLimitMs));
        statMinFightHits = Math.max(1, Math.min(MAX_FIGHT_HITS, statMinFightHits));
        tradeGapMs = Math.max(500, Math.min(5000, tradeGapMs));
        fsLayout = fsLayout >= FightSummary.LAYOUT_TWO_LINES && fsLayout <= FightSummary.LAYOUT_COLUMN ? fsLayout : FightSummary.LAYOUT_TWO_LINES;
        fsBgOpacity = Math.max(0, Math.min(100, fsBgOpacity));
        fsDelaySec = Math.max(3, Math.min(30, fsDelaySec));
        fsShowSec = Math.max(2, Math.min(15, fsShowSec));
        fsScale = Double.isFinite(fsScale) ? Math.max(MIN_HUD_SCALE, Math.min(MAX_HUD_SCALE, fsScale)) : 1.0;
        fsX = unit(fsX, DEFAULT_HUD_X);
        fsY = unit(fsY, 0.08);
        // Custom themes: unique ids, at most MAX_CUSTOM, no ';' in names (code separator).
        List<ThemeSpec> themes = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (ThemeSpec t : customThemes) {
            if (t == null || Themes.isBuiltin(t.id()) || !ids.add(t.id()) || themes.size() >= Themes.MAX_CUSTOM) continue;
            String n = Themes.cleanName(t.name());
            themes.add(n.equals(t.name()) && !n.isEmpty() ? t : t.withName(n.isEmpty() ? t.id() : n));
        }
        customThemes = themes;
        if (theme == null || !Themes.find(theme, customThemes).id().equals(theme)) theme = Themes.DEFAULT_ID;
        if (indicators == null) indicators = new IndicatorConfig();
        indicators.clamp();
        return this;
    }

    public StatFilter statFilter() {
        return new StatFilter(statSwordOnly ? StatFilter.WeaponView.SWORD : StatFilter.WeaponView.ALL,
                statNoTeammates, statNoNpc, statHighPing, statPingLimitMs, statMinFightHits, statHandNoTrade);
    }

    public JumpResetEvaluator.Params jumpParams() {
        return new JumpResetEvaluator.Params(jrLowerMs, jrUpperMs, jrPreMs, jrPostMs, jrExcludeHeld, jrSeparateFlyOut);
    }

    public Settings copy() {
        return fromMap(toMap());
    }

    /** Indicators are not copied: the draft holds a stale copy of them. */
    public void copyFrom(Settings o) {
        Settings c = o.copy();
        bufferMinutes = c.bufferMinutes;
        hudVisible = c.hudVisible;
        hudX = c.hudX;
        hudY = c.hudY;
        hudScale = c.hudScale;
        debugLog = c.debugLog;
        autoSave = c.autoSave;
        bufferAutoSave = c.bufferAutoSave;
        clearOnServerChange = c.clearOnServerChange;
        jrLowerMs = c.jrLowerMs;
        jrUpperMs = c.jrUpperMs;
        jrPreMs = c.jrPreMs;
        jrPostMs = c.jrPostMs;
        jrExcludeHeld = c.jrExcludeHeld;
        jrSeparateFlyOut = c.jrSeparateFlyOut;
        interpMs = c.interpMs;
        hudBgOpacity = c.hudBgOpacity;
        hudFormat = c.hudFormat;
        hudTextColor = c.hudTextColor;
        hudShowDot = c.hudShowDot;
        hudBlink = c.hudBlink;
        hudShadow = c.hudShadow;
        hudHideWhenPaused = c.hudHideWhenPaused;
        storageLimitMb = c.storageLimitMb;
        autoDeleteDays = c.autoDeleteDays;
        soundOnSave = c.soundOnSave;
        soundVolume = c.soundVolume;
        language = c.language;
        statSwordOnly = c.statSwordOnly;
        statHandNoTrade = c.statHandNoTrade;
        statNoTeammates = c.statNoTeammates;
        statNoNpc = c.statNoNpc;
        statHighPing = c.statHighPing;
        statPingLimitMs = c.statPingLimitMs;
        statMinFightHits = c.statMinFightHits;
        tradeGapMs = c.tradeGapMs;
        tradeByWeight = c.tradeByWeight;
        recordPositions = c.recordPositions;
        recordActions = c.recordActions;
        replayHidden = new java.util.ArrayList<>(c.replayHidden);
        replayLayout = new java.util.ArrayList<>(c.replayLayout);
        recordInput = c.recordInput;
        recordKnockback = c.recordKnockback;
        recordTaken = c.recordTaken;
        fightSummary = c.fightSummary;
        expertMode = c.expertMode;
        uiStyle = c.uiStyle;
        navStyle = c.navStyle;
        dsRadius = c.dsRadius;
        dsWindowAlpha = c.dsWindowAlpha;
        dsPanelAlpha = c.dsPanelAlpha;
        dsWidgets = c.dsWidgets;
        dsShadow = c.dsShadow;
        dsCaps = c.dsCaps;
        dsBorders = c.dsBorders;
        dsLabels = c.dsLabels;
        setupDone = c.setupDone;
        reportStep = c.reportStep;
        reportByDay = c.reportByDay;
        goals = c.goals;
        fsTitle = c.fsTitle;
        fsHits = c.fsHits;
        fsJr = c.fsJr;
        fsCombo = c.fsCombo;
        fsTrades = c.fsTrades;
        fsReach = c.fsReach;
        fsThreeBlock = c.fsThreeBlock;
        fsTaken = c.fsTaken;
        jrTraining = c.jrTraining;
        fsColors = c.fsColors;
        fsLayout = c.fsLayout;
        fsBgOpacity = c.fsBgOpacity;
        fsDelaySec = c.fsDelaySec;
        fsShowSec = c.fsShowSec;
        fsScale = c.fsScale;
        fsNearRec = c.fsNearRec;
        fsX = c.fsX;
        fsY = c.fsY;
        theme = c.theme;
        customThemes = c.customThemes;
    }

    /** Positions and indicators are excluded: they apply immediately. */
    public int diffCount(Settings o) {
        Map<String, Object> a = toMap(), b = o.toMap();
        a.remove("hudX");
        a.remove("hudY");
        a.remove("fsX");
        a.remove("fsY");
        a.remove("indicators");
        a.remove("lastReport");
        a.remove("announced");
        int n = 0;
        for (Map.Entry<String, Object> e : a.entrySet()) if (!e.getValue().equals(b.get(e.getKey()))) n++;
        return n;
    }

    private static double unit(double v, double def) {
        return Double.isFinite(v) ? Math.max(0, Math.min(1, v)) : def;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bufferMinutes", bufferMinutes);
        m.put("hudVisible", hudVisible);
        m.put("hudX", hudX);
        m.put("hudY", hudY);
        m.put("hudScale", hudScale);
        m.put("debugLog", debugLog);
        m.put("autoSave", autoSave);
        m.put("bufferAutoSave", bufferAutoSave);
        m.put("clearOnServerChange", clearOnServerChange);
        m.put("jrLowerMs", jrLowerMs);
        m.put("jrUpperMs", jrUpperMs);
        m.put("jrPreMs", jrPreMs);
        m.put("jrPostMs", jrPostMs);
        m.put("jrExcludeHeld", jrExcludeHeld);
        m.put("jrSeparateFlyOut", jrSeparateFlyOut);
        m.put("interpMs", interpMs);
        m.put("hudBgOpacity", hudBgOpacity);
        m.put("hudFormat", hudFormat);
        m.put("hudTextColor", hudTextColor);
        m.put("hudShowDot", hudShowDot);
        m.put("hudBlink", hudBlink);
        m.put("hudShadow", hudShadow);
        m.put("hudHideWhenPaused", hudHideWhenPaused);
        m.put("storageLimitMb", storageLimitMb);
        m.put("autoDeleteDays", autoDeleteDays);
        m.put("soundOnSave", soundOnSave);
        m.put("soundVolume", soundVolume);
        m.put("language", language);
        m.put("statSwordOnly", statSwordOnly);
        m.put("statHandNoTrade", statHandNoTrade);
        m.put("statNoTeammates", statNoTeammates);
        m.put("statNoNpc", statNoNpc);
        m.put("statHighPing", statHighPing);
        m.put("statPingLimitMs", statPingLimitMs);
        m.put("statMinFightHits", statMinFightHits);
        m.put("tradeGapMs", tradeGapMs);
        m.put("tradeByWeight", tradeByWeight);
        m.put("recordPositions", recordPositions);
        m.put("recordActions", recordActions);
        m.put("replayHidden", new java.util.ArrayList<Object>(replayHidden));
        m.put("replayLayout", new java.util.ArrayList<Object>(replayLayout));
        m.put("recordInput", recordInput);
        m.put("recordKnockback", recordKnockback);
        m.put("recordTaken", recordTaken);
        m.put("fightSummary", fightSummary);
        m.put("expertMode", expertMode);
        m.put("uiStyle", uiStyle);
        m.put("navStyle", navStyle);
        m.put("design", designMap());
        m.put("styleRev", 2);
        m.put("setupDone", setupDone);
        m.put("reportStep", reportStep);
        m.put("reportByDay", reportByDay);
        m.put("lastReport", lastReport);
        m.put("goals", goals);
        m.put("announced", announced);
        m.put("fsTitle", fsTitle);
        m.put("fsHits", fsHits);
        m.put("fsJr", fsJr);
        m.put("fsCombo", fsCombo);
        m.put("fsTrades", fsTrades);
        m.put("fsReach", fsReach);
        m.put("fsThreeBlock", fsThreeBlock);
        m.put("fsTaken", fsTaken);
        m.put("jrTraining", jrTraining);
        m.put("fsColors", fsColors);
        m.put("fsLayout", fsLayout);
        m.put("fsBgOpacity", fsBgOpacity);
        m.put("fsDelaySec", fsDelaySec);
        m.put("fsShowSec", fsShowSec);
        m.put("fsScale", fsScale);
        m.put("fsNearRec", fsNearRec);
        m.put("fsX", fsX);
        m.put("fsY", fsY);
        m.put("theme", theme);
        List<Object> themes = new ArrayList<>();
        for (ThemeSpec t : customThemes) themes.add(t.toMap());
        m.put("customThemes", themes);
        m.put("indicators", indicators.toMap());
        return m;
    }

    public static Settings fromMap(Map<?, ?> m) {
        Settings s = new Settings();
        if (m.get("bufferMinutes") instanceof Number n) s.bufferMinutes = n.intValue();
        if (m.get("hudVisible") instanceof Boolean b) s.hudVisible = b;
        if (m.get("hudX") instanceof Number n) s.hudX = n.doubleValue();
        if (m.get("hudY") instanceof Number n) s.hudY = n.doubleValue();
        if (m.get("hudScale") instanceof Number n) s.hudScale = n.doubleValue();
        if (m.get("debugLog") instanceof Boolean b) s.debugLog = b;
        if (m.get("autoSave") instanceof Boolean b) s.autoSave = b;
        if (m.get("bufferAutoSave") instanceof Number n) s.bufferAutoSave = n.intValue();
        if (m.get("clearOnServerChange") instanceof Boolean b) s.clearOnServerChange = b;
        if (m.get("jrLowerMs") instanceof Number n) s.jrLowerMs = n.intValue();
        if (m.get("jrUpperMs") instanceof Number n) s.jrUpperMs = n.intValue();
        if (m.get("jrPreMs") instanceof Number n) s.jrPreMs = n.intValue();
        if (m.get("jrPostMs") instanceof Number n) s.jrPostMs = n.intValue();
        if (m.get("jrExcludeHeld") instanceof Boolean b) s.jrExcludeHeld = b;
        if (m.get("jrSeparateFlyOut") instanceof Boolean b) s.jrSeparateFlyOut = b;
        if (m.get("interpMs") instanceof Number n) s.interpMs = n.intValue();
        if (m.get("hudBgOpacity") instanceof Number n) s.hudBgOpacity = n.intValue();
        if (m.get("hudFormat") instanceof Number n) s.hudFormat = n.intValue();
        if (m.get("hudTextColor") instanceof Number n) s.hudTextColor = n.intValue();
        if (m.get("hudShowDot") instanceof Boolean b) s.hudShowDot = b;
        if (m.get("hudBlink") instanceof Boolean b) s.hudBlink = b;
        if (m.get("hudShadow") instanceof Boolean b) s.hudShadow = b;
        if (m.get("hudHideWhenPaused") instanceof Boolean b) s.hudHideWhenPaused = b;
        if (m.get("storageLimitMb") instanceof Number n) s.storageLimitMb = n.intValue();
        if (m.get("autoDeleteDays") instanceof Number n) s.autoDeleteDays = n.intValue();
        if (m.get("soundOnSave") instanceof Boolean b) s.soundOnSave = b;
        if (m.get("soundVolume") instanceof Number n) s.soundVolume = n.intValue();
        if (m.get("language") instanceof Number n) s.language = n.intValue();
        if (m.get("statSwordOnly") instanceof Boolean b) s.statSwordOnly = b;
        if (m.get("statHandNoTrade") instanceof Boolean b) s.statHandNoTrade = b;
        if (m.get("statNoTeammates") instanceof Boolean b) s.statNoTeammates = b;
        if (m.get("statNoNpc") instanceof Boolean b) s.statNoNpc = b;
        if (m.get("statHighPing") instanceof Boolean b) s.statHighPing = b;
        if (m.get("statPingLimitMs") instanceof Number n) s.statPingLimitMs = n.intValue();
        if (m.get("statMinFightHits") instanceof Number n) s.statMinFightHits = n.intValue();
        if (m.get("tradeGapMs") instanceof Number n) s.tradeGapMs = n.intValue();
        if (m.get("tradeByWeight") instanceof Boolean b) s.tradeByWeight = b;
        if (m.get("recordPositions") instanceof Boolean b) s.recordPositions = b;
        if (m.get("recordActions") instanceof Boolean b) s.recordActions = b;
        if (m.get("replayLayout") instanceof java.util.List<?> l) {
            s.replayLayout = new java.util.ArrayList<>();
            for (Object o : l) if (o != null) s.replayLayout.add(o.toString());
        }
        if (m.get("replayHidden") instanceof java.util.List<?> l) {
            s.replayHidden = new java.util.ArrayList<>();
            for (Object o : l) if (o != null) s.replayHidden.add(o.toString());
        }
        if (m.get("recordInput") instanceof Boolean b) s.recordInput = b;
        if (m.get("recordKnockback") instanceof Boolean b) s.recordKnockback = b;
        if (m.get("recordTaken") instanceof Boolean b) s.recordTaken = b;
        if (m.get("fightSummary") instanceof Boolean b) s.fightSummary = b;
        if (m.get("expertMode") instanceof Boolean b) s.expertMode = b;
        if (m.get("uiStyle") instanceof Number n) s.uiStyle = n.intValue();
        if (m.get("navStyle") instanceof Number n) s.navStyle = n.intValue();
        s.readDesign(m.get("design"));
        if (m.get("setupDone") instanceof Boolean b) s.setupDone = b;
        if (m.get("reportStep") instanceof Number n) s.reportStep = n.intValue();
        if (m.get("reportByDay") instanceof Boolean b) s.reportByDay = b;
        if (m.get("lastReport") instanceof Number n) s.lastReport = n.intValue();
        if (m.get("goals") instanceof String g) s.goals = g;
        if (m.get("announced") instanceof String g) s.announced = g;
        if (m.get("fsTitle") instanceof Boolean b) s.fsTitle = b;
        if (m.get("fsHits") instanceof Boolean b) s.fsHits = b;
        if (m.get("fsJr") instanceof Boolean b) s.fsJr = b;
        if (m.get("fsCombo") instanceof Boolean b) s.fsCombo = b;
        if (m.get("fsTrades") instanceof Boolean b) s.fsTrades = b;
        if (m.get("fsReach") instanceof Boolean b) s.fsReach = b;
        if (m.get("fsThreeBlock") instanceof Boolean b) s.fsThreeBlock = b;
        if (m.get("fsTaken") instanceof Boolean b) s.fsTaken = b;
        if (m.get("jrTraining") instanceof Boolean b) s.jrTraining = b;
        if (m.get("fsColors") instanceof Boolean b) s.fsColors = b;
        if (m.get("fsLayout") instanceof Number n) s.fsLayout = n.intValue();
        if (m.get("fsBgOpacity") instanceof Number n) s.fsBgOpacity = n.intValue();
        if (m.get("fsDelaySec") instanceof Number n) s.fsDelaySec = n.intValue();
        if (m.get("fsShowSec") instanceof Number n) s.fsShowSec = n.intValue();
        if (m.get("fsScale") instanceof Number n) s.fsScale = n.doubleValue();
        if (m.get("fsNearRec") instanceof Boolean b) s.fsNearRec = b;
        if (m.get("fsX") instanceof Number n) s.fsX = n.doubleValue();
        if (m.get("fsY") instanceof Number n) s.fsY = n.doubleValue();
        if (m.get("theme") instanceof String th) s.theme = th;
        // Before the style revision the Java/NoRisk styles had fixed colors: start them with their own theme once.
        if (!(m.get("styleRev") instanceof Number) && s.uiStyle != Themes.STYLE_CLASSIC) s.theme = Themes.themeForStyle(s.uiStyle);
        if (m.get("customThemes") instanceof List<?> l) {
            for (Object o : l) {
                ThemeSpec t = ThemeSpec.fromMap(o, Themes.defaultTheme());
                if (t != null) s.customThemes.add(t);
            }
        }
        s.indicators = IndicatorConfig.fromMap(m.get("indicators"));
        return s.clamp();
    }

    public static Settings load(Path file) {
        try {
            if (!Files.exists(file)) return new Settings();
            Object o = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            return o instanceof Map<?, ?> m ? fromMap(m) : new Settings();
        } catch (IOException | RuntimeException e) {
            return new Settings();
        }
    }

    public void save(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Json.write(toMap()), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
