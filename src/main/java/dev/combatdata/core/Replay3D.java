package dev.combatdata.core;

import java.util.*;

/**
 * Data model of the 3D replay, built once from a recording: player poses per tick (interpolated between ticks),
 * equipment over time, the blocks around the fight with their changes, and the events to mark (hits, actions,
 * rounds). No Minecraft classes here, so it is testable.
 */
public final class Replay3D {
    /** Poses further apart than this are not interpolated: the player is not drawn in the gap. */
    public static final long MAX_GAP_MS = 1000;

    public static boolean replayOnly(Event e) {
        return e instanceof PoseEvent || e instanceof EquipEvent || e instanceof TerrainEvent || e instanceof BlockChangeEvent
                || e instanceof InventoryEvent;
    }

    private final List<PoseEvent> frames = new ArrayList<>();
    private final long[] frameT;
    private final Map<UUID, List<EquipEvent>> equips = new HashMap<>();
    private final List<TerrainEvent> terrains = new ArrayList<>();
    private final List<BlockChangeEvent> changes = new ArrayList<>();
    private final List<ActionEvent> actions = new ArrayList<>();
    private final List<InventoryEvent> inventories = new ArrayList<>();
    private final List<AttackEvent> attacks = new ArrayList<>();
    private final List<IncomingHitEvent> incoming = new ArrayList<>();
    private final List<ModeStats.Round> rounds;
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final UUID self;

    public Replay3D(Recording r) {
        UUID me = r.playerUuid();
        for (Event e : r.events()) {
            switch (e) {
                case PoseEvent p -> {
                    frames.add(p);
                    for (PoseEvent.Pose q : p.players()) {
                        if (q.name() != null) names.putIfAbsent(q.id(), q.name());
                        if (me == null && q.has(PoseEvent.SELF)) me = q.id();
                    }
                }
                case EquipEvent q -> equips.computeIfAbsent(q.id(), k -> new ArrayList<>()).add(q);
                case TerrainEvent q -> terrains.add(q);
                case BlockChangeEvent q -> changes.add(q);
                case ActionEvent a -> actions.add(a);
                case InventoryEvent q -> inventories.add(q);
                case AttackEvent a -> attacks.add(a);
                case IncomingHitEvent h -> incoming.add(h);
                default -> {
                }
            }
        }
        self = me;
        Comparator<Event> byT = Comparator.comparingLong(Event::t);
        frames.sort(byT);
        equips.values().forEach(l -> l.sort(byT));
        terrains.sort(byT);
        changes.sort(byT);
        actions.sort(byT);
        inventories.sort(byT);
        attacks.sort(byT);
        incoming.sort(byT);
        frameT = new long[frames.size()];
        for (int i = 0; i < frameT.length; i++) frameT[i] = frames.get(i).t();
        rounds = ModeStats.rounds(r.events());
        if (r.player() != null && self != null) names.putIfAbsent(self, r.player());
    }

    public boolean empty() {
        return frames.isEmpty();
    }

    public long start() {
        return frames.isEmpty() ? 0 : frameT[0];
    }

    public long end() {
        return frames.isEmpty() ? 0 : frameT[frameT.length - 1];
    }

    public UUID self() {
        return self;
    }

    public String name(UUID id) {
        String n = names.get(id);
        return n != null ? n : id == null ? "?" : id.toString().substring(0, 8);
    }

    public List<ActionEvent> actions() {
        return actions;
    }

    public List<AttackEvent> attacks() {
        return attacks;
    }

    public List<IncomingHitEvent> incoming() {
        return incoming;
    }

    public List<ModeStats.Round> rounds() {
        return rounds;
    }

    public boolean hasTerrain() {
        return !terrains.isEmpty();
    }

    /** Index of the last frame at or before t, -1 if none. */
    public int frameAt(long t) {
        int i = Arrays.binarySearch(frameT, t);
        return i >= 0 ? lastOf(i) : -i - 2;
    }

    private int lastOf(int i) {
        while (i + 1 < frameT.length && frameT[i + 1] == frameT[i]) i++;
        return i;
    }

    public PoseEvent frame(int i) {
        return i < 0 || i >= frames.size() ? null : frames.get(i);
    }

    public int frames() {
        return frames.size();
    }

    /** Players drawn at time t: everyone in the frame at or before t, if that frame is not stale. */
    public List<UUID> playersAt(long t) {
        int i = frameAt(t);
        if (i < 0 || t - frameT[i] > MAX_GAP_MS) return List.of();
        List<UUID> out = new ArrayList<>();
        for (PoseEvent.Pose p : frames.get(i).players()) out.add(p.id());
        return out;
    }

    /** All players that appear anywhere in the replay, ours first. */
    public List<UUID> players() {
        LinkedHashSet<UUID> s = new LinkedHashSet<>();
        if (self != null) s.add(self);
        for (PoseEvent f : frames) for (PoseEvent.Pose p : f.players()) s.add(p.id());
        return new ArrayList<>(s);
    }

    /**
     * Pose of a player at t, linearly interpolated between the two surrounding ticks (angles the short way round).
     * Flags, health and items come from the earlier tick. Null when the player is not in the replay at t.
     */
    public PoseEvent.Pose poseAt(UUID id, long t) {
        int i = frameAt(t);
        if (i < 0) return null;
        PoseEvent.Pose a = frames.get(i).find(id);
        if (a == null || t - frameT[i] > MAX_GAP_MS) return null;
        if (i + 1 >= frames.size()) return a;
        PoseEvent.Pose b = frames.get(i + 1).find(id);
        long dt = frameT[i + 1] - frameT[i];
        if (b == null || dt <= 0 || dt > MAX_GAP_MS) return a;
        double k = Math.max(0, Math.min(1, (t - frameT[i]) / (double) dt));
        float swing = b.swing() >= a.swing() ? (float) (a.swing() + (b.swing() - a.swing()) * k) : a.swing();
        return new PoseEvent.Pose(id, a.name(), lerp(a.x(), b.x(), k), lerp(a.y(), b.y(), k), lerp(a.z(), b.z(), k),
                angle(a.yaw(), b.yaw(), k), (float) lerp(a.pitch(), b.pitch(), k), angle(a.headYaw(), b.headYaw(), k),
                angle(a.bodyYaw(), b.bodyYaw(), k), a.flags(), swing, a.health(), a.hurt(), a.useTicks());
    }

    static double lerp(double a, double b, double k) {
        return a + (b - a) * k;
    }

    static float angle(float a, float b, double k) {
        float d = b - a;
        d = (float) (d - 360.0 * Math.floor((d + 180.0) / 360.0));
        return (float) (a + d * k);
    }

    /** Walk animation: horizontal distance moved in the last ticks, the same idea vanilla uses. */
    public float walkSpeed(UUID id, long t) {
        PoseEvent.Pose now = poseAt(id, t), before = poseAt(id, t - 50);
        if (now == null || before == null) return 0;
        double d = Math.hypot(now.x() - before.x(), now.z() - before.z());
        return (float) Math.min(1, d * 4);
    }

    /** Distance walked up to t, for the walk animation phase. */
    public float walkPos(UUID id, long t) {
        int i = frameAt(t);
        double sum = 0;
        PoseEvent.Pose prev = null;
        for (int k = Math.max(0, i - 200); k <= i && k >= 0; k++) {
            PoseEvent.Pose p = frames.get(k).find(id);
            if (p != null && prev != null) sum += Math.hypot(p.x() - prev.x(), p.z() - prev.z());
            prev = p;
        }
        return (float) (sum * 4);
    }

    /** Item ids (6 slots, see {@link EquipEvent}) of a player at t; empty list when unknown. */
    public List<String> equipAt(UUID id, long t) {
        List<EquipEvent> l = equips.get(id);
        if (l == null || l.isEmpty()) return List.of();
        EquipEvent best = l.get(0);
        for (EquipEvent e : l) {
            if (e.t() > t) break;
            best = e;
        }
        return best.items();
    }

    /** Our inventory at t (the last snapshot at or before t, else the first); null when none was recorded. */
    public InventoryEvent inventoryAt(long t) {
        if (inventories.isEmpty()) return null;
        InventoryEvent best = inventories.get(0);
        for (InventoryEvent e : inventories) {
            if (e.t() > t) break;
            best = e;
        }
        return best;
    }

    // ---- blocks ----

    private int cachedTerrain = -2;
    private int cachedChanges = -1;
    private Map<Long, String> cachedBlocks = Map.of();

    public static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    public static int keyX(long k) {
        return (int) (k >> 38) << 6 >> 6;
    }

    public static int keyZ(long k) {
        return (int) ((k >> 12) & 0x3FFFFFF) << 6 >> 6;
    }

    public static int keyY(long k) {
        return (int) (k & 0xFFF) << 20 >> 20;
    }

    /**
     * Blocks at time t (position key to state string): the latest terrain snapshot at or before t (the first one if
     * t is earlier), plus every change after that snapshot up to t. The map is cached and reused while it is valid.
     */
    public Map<Long, String> blocksAt(long t) {
        if (terrains.isEmpty()) return Map.of();
        int ti = 0;
        for (int i = 0; i < terrains.size(); i++) if (terrains.get(i).t() <= t) ti = i;
        TerrainEvent base = terrains.get(ti);
        int ci = 0;
        while (ci < changes.size() && changes.get(ci).t() <= t) ci++;
        if (ti == cachedTerrain && ci == cachedChanges) return cachedBlocks;
        Map<Long, String> m;
        int from;
        if (ti == cachedTerrain && ci > cachedChanges && cachedChanges >= 0) {
            m = new HashMap<>(cachedBlocks);
            from = cachedChanges;
        } else {
            m = new HashMap<>();
            for (int y = 0; y < base.sy(); y++) {
                for (int z = 0; z < base.sz(); z++) {
                    for (int x = 0; x < base.sx(); x++) {
                        int p = base.blocks()[(y * base.sz() + z) * base.sx() + x];
                        if (p > 0 && p < base.palette().size()) m.put(key(base.ox() + x, base.oy() + y, base.oz() + z), base.palette().get(p));
                    }
                }
            }
            from = 0;
        }
        for (int i = from; i < ci; i++) {
            BlockChangeEvent c = changes.get(i);
            if (c.t() < base.t()) continue;
            for (BlockChangeEvent.Change ch : c.changes()) {
                long k = key(ch.x(), ch.y(), ch.z());
                if (ch.state() == null) m.remove(k);
                else m.put(k, ch.state());
            }
        }
        cachedTerrain = ti;
        cachedChanges = ci;
        cachedBlocks = Collections.unmodifiableMap(m);
        return cachedBlocks;
    }

    /** Center of the fight at t (between the players), for the overview camera. */
    public double[] center(long t) {
        int i = frameAt(t);
        if (i < 0) i = 0;
        if (frames.isEmpty()) return new double[]{0, 64, 0};
        double x = 0, y = 0, z = 0;
        int n = 0;
        for (PoseEvent.Pose p : frames.get(i).players()) {
            x += p.x();
            y += p.y();
            z += p.z();
            n++;
        }
        return n == 0 ? new double[]{0, 64, 0} : new double[]{x / n, y / n, z / n};
    }

    /** Next playback time: skips long gaps between fights like the top-down replay. */
    public long advance(long t, long stepMs) {
        if (frames.isEmpty()) return t;
        long next = t + stepMs;
        int i = frameAt(t);
        if (i + 1 < frameT.length && frameT[i + 1] - Math.max(t, i >= 0 ? frameT[i] : t) > Replay.SKIP_GAP_MS && next < frameT[i + 1]) {
            next = frameT[i + 1];
        }
        return Math.min(next, end());
    }
}
