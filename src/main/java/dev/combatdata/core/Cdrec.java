package dev.combatdata.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * .cdrec: gzipped JSON Lines. Line 1 is a header with a summary (the recordings list reads only that),
 * then one event per line; "k" is the event type.
 */
public final class Cdrec {
    public static final String EXT = ".cdrec";

    private Cdrec() {
    }

    public record Header(int schema, String player, UUID playerUuid, String mcVersion, long wallStartMs,
                         long durationMs, int attacks, int hitsConfirmed, int incoming, int jumps, List<String> servers,
                         List<String> opponents, int notRecorded) {
        public Header(int schema, String player, UUID playerUuid, String mcVersion, long wallStartMs, long durationMs,
                      int attacks, int hitsConfirmed, int incoming, int jumps, List<String> servers, List<String> opponents) {
            this(schema, player, playerUuid, mcVersion, wallStartMs, durationMs, attacks, hitsConfirmed, incoming, jumps,
                    servers, opponents, 0);
        }
    }

    public static void write(Path file, Recording r, String modVersion) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        writeTo(Files.newOutputStream(tmp), r, modVersion);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** The file format to any stream (closes it): gzip of one JSON header line and one line per event. */
    public static void writeTo(java.io.OutputStream raw, Recording r, String modVersion) throws IOException {
        try (Writer out = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(raw), StandardCharsets.UTF_8))) {
            out.write(Json.write(header(r, modVersion)));
            out.write('\n');
            for (Event e : r.events()) {
                out.write(Json.write(encode(e)));
                out.write('\n');
            }
        }
    }

    public static Recording read(Path file) throws IOException {
        return readFrom(Files.newInputStream(file));
    }

    public static Recording readFrom(java.io.InputStream raw) throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8))) {
            String first = in.readLine();
            if (first == null) throw new IOException("Пустой файл записи");
            Map<String, Object> h = obj(Json.parse(first));
            List<Event> ev = new ArrayList<>();
            // A damaged line is skipped and a truncated archive keeps the events read so far,
            // so one bad spot does not make the whole recording unreadable.
            while (true) {
                String line;
                try {
                    line = in.readLine();
                } catch (IOException ex) {
                    if (ev.isEmpty()) throw ex;
                    break;
                }
                if (line == null) break;
                if (line.isBlank()) continue;
                try {
                    Event e = decode(obj(Json.parse(line)));
                    if (e != null) ev.add(e);
                } catch (RuntimeException ignored) {
                }
            }
            return new Recording(i(h, "schema"), s(h, "player"), uuid(h, "uuid"), s(h, "mc"), l(h, "wallStart"),
                    l(h, "duration"), ev, Features.parse(h.get("notRecorded")));
        }
    }

    public static Header readHeader(Path file) throws IOException {
        try (BufferedReader in = reader(file)) {
            String first = in.readLine();
            if (first == null) throw new IOException("Пустой файл записи");
            Map<String, Object> h = obj(Json.parse(first));
            Map<String, Object> sum = obj(h.getOrDefault("summary", new LinkedHashMap<>()));
            return new Header(i(h, "schema"), s(h, "player"), uuid(h, "uuid"), s(h, "mc"), l(h, "wallStart"),
                    l(h, "duration"), i(sum, "attacks"), i(sum, "hits"), i(sum, "incoming"), i(sum, "jumps"),
                    strList(sum.get("servers")), strList(sum.get("opponents")), Features.parse(h.get("notRecorded")));
        }
    }

    private static BufferedReader reader(Path file) throws IOException {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8));
    }

    private static Map<String, Object> header(Recording r, String modVersion) {
        int attacks = 0, hits = 0, incoming = 0, jumps = 0;
        Set<String> servers = new LinkedHashSet<>(), opp = new LinkedHashSet<>();
        for (Event e : r.events()) {
            if (e instanceof AttackEvent a) {
                attacks++;
                if (a.outcome() == Outcome.HIT_CONFIRMED) hits++;
                if (a.targetName() != null) opp.add(a.targetName());
            } else if (e instanceof IncomingHitEvent h) {
                incoming++;
                if (h.attackerName() != null) opp.add(h.attackerName());
            } else if (e instanceof JumpEvent) jumps++;
            else if (e instanceof SegmentEvent s && s.server() != null) servers.add(s.server());
        }
        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("attacks", attacks);
        sum.put("hits", hits);
        sum.put("incoming", incoming);
        sum.put("jumps", jumps);
        sum.put("servers", new ArrayList<>(servers));
        sum.put("opponents", new ArrayList<>(opp));
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("format", "combatdata");
        h.put("schema", r.schema());
        h.put("mod", modVersion);
        h.put("mc", r.mcVersion());
        h.put("player", r.player());
        h.put("uuid", r.playerUuid() == null ? null : r.playerUuid().toString());
        h.put("wallStart", r.wallStartMs());
        h.put("duration", r.durationMs());
        h.put("summary", sum);
        if (r.notRecorded() != 0) h.put("notRecorded", Features.names(r.notRecorded()));
        return h;
    }

    static Map<String, Object> encode(Event e) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (e) {
            case AttackEvent a -> {
                m.put("k", "A"); m.put("t", a.t()); m.put("tick", a.tick());
                m.put("target", str(a.target())); m.put("name", a.targetName());
                m.put("out", a.outcome().name()); m.put("type", a.type().name());
                AttackFlags f = a.flags();
                m.put("spr", f.sprinting()); m.put("gnd", f.onGround()); m.put("fall", f.fallDistance());
                m.put("climb", f.onClimbable()); m.put("water", f.inWater()); m.put("restr", f.restricted());
                m.put("ride", f.passenger()); m.put("sword", f.sword()); m.put("slow", f.slowHorizontal());
                m.put("str", a.strength()); m.put("reach", a.reach()); m.put("aim", a.aimTotalDeg());
                m.put("aimY", a.aimYawDeg()); m.put("aimP", a.aimPitchDeg()); m.put("u", a.hitU()); m.put("v", a.hitV());
                m.put("ping", a.pingMs()); m.put("click", a.clickT()); m.put("ray", a.rayDist());
                m.put("range", a.range()); m.put("selfV", a.selfTowardBps()); m.put("tgtV", a.targetAwayBps());
                m.put("tgtPing", a.targetPingMs()); m.put("cd", a.cooldownTicks());
                if (a.item() != null) m.put("item", a.item());
                if (a.weapon() != null) m.put("weapon", a.weapon().name());
                if (a.team() != Relation.TEAM_UNKNOWN) m.put("team", a.team());
                if (Double.isFinite(a.sideBps())) m.put("side", a.sideBps());
                if (Double.isFinite(a.targetUpBps())) m.put("tgtUp", a.targetUpBps());
                if (Double.isFinite(a.yawRateDps())) m.put("yawRate", a.yawRateDps());
            }
            case IncomingHitEvent h -> {
                m.put("k", "I"); m.put("t", h.t()); m.put("tick", h.tick());
                m.put("from", str(h.attacker())); m.put("name", h.attackerName());
                m.put("gnd", h.groundedAtHit()); m.put("held", h.jumpHeld()); m.put("kb", h.knockbackApplied());
                m.put("ping", h.pingMs()); m.put("kbAway", h.kbAway());
                if (h.kind() != null) m.put("hitKind", h.kind().name());
                if (h.projectile() != null) m.put("proj", h.projectile());
                if (h.attackerWeapon() != null) m.put("weapon", h.attackerWeapon().name());
                if (h.attackerItem() != null) m.put("item", h.attackerItem());
                if (h.team() != Relation.TEAM_UNKNOWN) m.put("team", h.team());
                if (Double.isFinite(h.reach())) {
                    m.put("reach", h.reach()); m.put("range", h.range()); m.put("attV", h.attackerTowardBps());
                    m.put("selfV", h.selfAwayBps()); m.put("attPing", h.attackerPingMs());
                }
                if (h.attackerCrit() >= 0) {
                    m.put("crit", h.attackerCrit());
                }
            }
            case JumpEvent j -> {
                m.put("k", "J"); m.put("t", j.t()); m.put("tick", j.tick()); m.put("gnd", j.onGround());
                m.put("press", j.pressT()); m.put("keys", j.keys());
            }
            case PingEvent p -> { m.put("k", "P"); m.put("t", p.t()); m.put("ping", p.pingMs()); }
            case InputEvent in -> {
                m.put("k", "N"); m.put("t", in.t()); m.put("tick", in.tick()); m.put("in", in.what().name()); m.put("on", in.on());
            }
            case PositionEvent p -> {
                // Compact: "p" [x, y, z, yaw], "o" [[uuid, x, y, z, yaw], ...]; 0.01 block and 0.1° precision is plenty.
                m.put("k", "X"); m.put("t", p.t()); m.put("tick", p.tick());
                m.put("p", List.of(r2(p.x()), r2(p.y()), r2(p.z()), r1(p.yaw())));
                List<Object> o = new ArrayList<>(p.others().size());
                for (PositionEvent.Other x : p.others()) o.add(List.of(x.id().toString(), r2(x.x()), r2(x.y()), r2(x.z()), r1(x.yaw())));
                m.put("o", o);
            }
            case MarkerEvent mk -> { m.put("k", "M"); m.put("t", mk.t()); m.put("label", mk.label()); }
            case SegmentEvent s -> {
                m.put("k", "S"); m.put("t", s.t()); m.put("server", s.server()); m.put("dim", s.dimension());
                m.put("wall", s.wallStartMs());
            }
            case ActionEvent a -> {
                m.put("k", "G"); m.put("t", a.t()); m.put("tick", a.tick()); m.put("act", a.action().name());
                m.put("self", a.self()); m.put("who", str(a.who())); m.put("name", a.whoName());
                if (a.item() != null) m.put("item", a.item());
                if (Double.isFinite(a.value())) m.put("val", r2(a.value()));
                m.put("ev", a.evidenceOr().name());
            }
            case PoseEvent pe -> {
                // Compact rows: [uuid, name, x, y, z, yaw, pitch, headYaw, bodyYaw, flags, swing, health, hurt, useTicks]
                m.put("k", "F"); m.put("t", pe.t()); m.put("tick", pe.tick());
                List<Object> rows = new ArrayList<>(pe.players().size());
                for (PoseEvent.Pose q : pe.players()) {
                    List<Object> row = new ArrayList<>(14);
                    row.add(q.id().toString()); row.add(q.name());
                    row.add(r3(q.x())); row.add(r3(q.y())); row.add(r3(q.z()));
                    row.add(r1(q.yaw())); row.add(r1(q.pitch())); row.add(r1(q.headYaw())); row.add(r1(q.bodyYaw()));
                    row.add(q.flags()); row.add(r2(q.swing())); row.add(Float.isFinite(q.health()) ? r1(q.health()) : null);
                    row.add(q.hurt()); row.add(q.useTicks());
                    rows.add(row);
                }
                m.put("p", rows);
            }
            case EquipEvent q -> {
                m.put("k", "Q"); m.put("t", q.t()); m.put("id", str(q.id())); m.put("items", new ArrayList<Object>(q.items()));
            }
            case TerrainEvent q -> {
                m.put("k", "T"); m.put("t", q.t());
                m.put("o", List.of(q.ox(), q.oy(), q.oz())); m.put("s", List.of(q.sx(), q.sy(), q.sz()));
                m.put("pal", new ArrayList<Object>(q.palette()));
                // Run-length pairs [count, paletteIndex]: terrain is mostly long runs of air, stone or dirt.
                List<Object> rle = new ArrayList<>();
                int[] b = q.blocks();
                for (int i = 0; i < b.length; ) {
                    int j = i;
                    while (j < b.length && b[j] == b[i]) j++;
                    rle.add(j - i);
                    rle.add(b[i]);
                    i = j;
                }
                m.put("rle", rle);
            }
            case BlockChangeEvent q -> {
                m.put("k", "B"); m.put("t", q.t());
                List<Object> c = new ArrayList<>();
                for (BlockChangeEvent.Change ch : q.changes()) {
                    List<Object> row = new ArrayList<>(4);
                    row.add(ch.x()); row.add(ch.y()); row.add(ch.z()); row.add(ch.state());
                    c.add(row);
                }
                m.put("c", c);
            }
            case InventoryEvent q -> {
                m.put("k", "V"); m.put("t", q.t()); m.put("sel", q.selected()); m.put("slots", new ArrayList<Object>(q.slots()));
            }
            case KitEvent kit -> {
                m.put("k", "K"); m.put("t", kit.t());
                m.put("inv", new LinkedHashMap<String, Object>(kit.items()));
            }
        }
        return m;
    }

    /** Unknown event types are skipped (null) so older versions can open newer recordings. */
    static Event decode(Map<String, Object> m) {
        String k = s(m, "k");
        if (k == null) return null;
        return switch (k) {
            case "A" -> new AttackEvent(l(m, "t"), i(m, "tick"), uuid(m, "target"), s(m, "name"),
                    Outcome.valueOf(s(m, "out")), HitType.valueOf(s(m, "type")),
                    new AttackFlags(b(m, "spr"), b(m, "gnd"), d(m, "fall"), b(m, "climb"), b(m, "water"),
                            b(m, "restr"), b(m, "ride"), b(m, "sword"), b(m, "slow")),
                    (float) d(m, "str"), d(m, "reach"), d(m, "aim"), d(m, "aimY"), d(m, "aimP"), d(m, "u"), d(m, "v"),
                    i(m, "ping"), l(m, "click"), d(m, "ray"), d(m, "range"), d(m, "selfV"), d(m, "tgtV"),
                    m.get("tgtPing") instanceof Number n ? n.intValue() : -1, (float) d(m, "cd"), s(m, "item"),
                    Weapon.parse(s(m, "weapon")), team(m), d(m, "side"), d(m, "tgtUp"), d(m, "yawRate"));
            case "I" -> new IncomingHitEvent(l(m, "t"), i(m, "tick"), uuid(m, "from"), s(m, "name"), b(m, "gnd"),
                    b(m, "held"), b(m, "kb"), i(m, "ping"), d(m, "kbAway"), IncomingHitEvent.Kind.parse(s(m, "hitKind")),
                    s(m, "proj"), Weapon.parse(s(m, "weapon")), s(m, "item"), team(m), d(m, "reach"), d(m, "range"),
                    d(m, "attV"), d(m, "selfV"), m.get("attPing") instanceof Number n ? n.intValue() : -1,
                    m.get("crit") instanceof Number c ? c.intValue() : -1);
            case "J" -> new JumpEvent(l(m, "t"), i(m, "tick"), b(m, "gnd"), l(m, "press"),
                    m.get("keys") instanceof Number n ? n.intValue() : JumpEvent.KEYS_UNKNOWN);
            case "P" -> new PingEvent(l(m, "t"), i(m, "ping"));
            case "N" -> {
                InputEvent.Input what = InputEvent.Input.parse(s(m, "in"));
                yield what == null ? null : new InputEvent(l(m, "t"), i(m, "tick"), what, b(m, "on"));
            }
            case "X" -> position(m);
            case "M" -> new MarkerEvent(l(m, "t"), s(m, "label"));
            case "S" -> new SegmentEvent(l(m, "t"), s(m, "server"), s(m, "dim"), l(m, "wall"));
            case "G" -> {
                ActionEvent.Action act = ActionEvent.Action.parse(s(m, "act"));
                Evidence ev = Evidence.parse(s(m, "ev"));
                yield act == null ? null : new ActionEvent(l(m, "t"), i(m, "tick"), act, b(m, "self"), uuid(m, "who"),
                        s(m, "name"), s(m, "item"), d(m, "val"), ev == null ? Evidence.OBSERVED : ev);
            }
            case "F" -> pose(m);
            case "Q" -> {
                List<String> items = new ArrayList<>();
                if (m.get("items") instanceof List<?> l) for (Object x : l) items.add(x == null ? null : x.toString());
                UUID id = uuid(m, "id");
                yield id == null ? null : new EquipEvent(l(m, "t"), id, Collections.unmodifiableList(items));
            }
            case "T" -> terrain(m);
            case "V" -> {
                List<String> sl = new ArrayList<>();
                if (m.get("slots") instanceof List<?> l) for (Object x : l) sl.add(x == null ? null : x.toString());
                yield new InventoryEvent(l(m, "t"), i(m, "sel"), Collections.unmodifiableList(sl));
            }
            case "B" -> {
                List<BlockChangeEvent.Change> ch = new ArrayList<>();
                if (m.get("c") instanceof List<?> l) {
                    for (Object x : l) {
                        if (x instanceof List<?> r && r.size() >= 4) {
                            ch.add(new BlockChangeEvent.Change((int) num(r, 0), (int) num(r, 1), (int) num(r, 2),
                                    r.get(3) == null ? null : r.get(3).toString()));
                        }
                    }
                }
                yield new BlockChangeEvent(l(m, "t"), List.copyOf(ch));
            }
            case "K" -> {
                Map<String, Integer> inv = new LinkedHashMap<>();
                if (m.get("inv") instanceof Map<?, ?> im) {
                    for (Map.Entry<?, ?> x : im.entrySet()) {
                        if (x.getKey() != null && x.getValue() instanceof Number n) inv.put(x.getKey().toString(), n.intValue());
                    }
                }
                yield new KitEvent(l(m, "t"), Map.copyOf(inv));
            }
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object o) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new IllegalArgumentException("Ожидался JSON-объект");
    }

    private static List<String> strList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x != null) out.add(x.toString());
        return out;
    }

    private static String str(UUID u) { return u == null ? null : u.toString(); }

    private static String s(Map<String, Object> m, String k) { Object v = m.get(k); return v == null ? null : v.toString(); }

    private static double d(Map<String, Object> m, String k) { Object v = m.get(k); return v instanceof Number n ? n.doubleValue() : Double.NaN; }

    private static long l(Map<String, Object> m, String k) { Object v = m.get(k); return v instanceof Number n ? n.longValue() : 0L; }

    private static int i(Map<String, Object> m, String k) { Object v = m.get(k); return v instanceof Number n ? n.intValue() : 0; }

    private static boolean b(Map<String, Object> m, String k) { return Boolean.TRUE.equals(m.get(k)); }

    private static double r2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static double r1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double num(List<?> l, int i) {
        return i < l.size() && l.get(i) instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    private static Event position(Map<String, Object> m) {
        if (!(m.get("p") instanceof List<?> p) || p.size() < 4) return null;
        List<PositionEvent.Other> others = new ArrayList<>();
        if (m.get("o") instanceof List<?> ol) {
            for (Object x : ol) {
                if (!(x instanceof List<?> o) || o.size() < 5) continue;
                try {
                    others.add(new PositionEvent.Other(UUID.fromString(String.valueOf(o.get(0))), num(o, 1), num(o, 2), num(o, 3),
                            (float) num(o, 4)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return new PositionEvent(l(m, "t"), i(m, "tick"), num(p, 0), num(p, 1), num(p, 2), (float) num(p, 3), List.copyOf(others));
    }

    private static double r3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    private static Event pose(Map<String, Object> m) {
        if (!(m.get("p") instanceof List<?> rows)) return null;
        List<PoseEvent.Pose> out = new ArrayList<>();
        for (Object x : rows) {
            if (!(x instanceof List<?> r) || r.size() < 14) continue;
            try {
                out.add(new PoseEvent.Pose(UUID.fromString(String.valueOf(r.get(0))), r.get(1) == null ? null : r.get(1).toString(),
                        num(r, 2), num(r, 3), num(r, 4), (float) num(r, 5), (float) num(r, 6), (float) num(r, 7), (float) num(r, 8),
                        (int) num(r, 9), (float) num(r, 10), (float) num(r, 11), (int) num(r, 12), (int) num(r, 13)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return new PoseEvent(l(m, "t"), i(m, "tick"), List.copyOf(out));
    }

    private static Event terrain(Map<String, Object> m) {
        if (!(m.get("o") instanceof List<?> o) || !(m.get("s") instanceof List<?> sz) || o.size() < 3 || sz.size() < 3) return null;
        int sx = (int) num(sz, 0), sy = (int) num(sz, 1), szz = (int) num(sz, 2);
        long n = (long) sx * sy * szz;
        if (sx <= 0 || sy <= 0 || szz <= 0 || n > 4_000_000) return null;
        List<String> pal = new ArrayList<>();
        if (m.get("pal") instanceof List<?> l) for (Object x : l) pal.add(x == null ? null : x.toString());
        int[] b = new int[(int) n];
        if (m.get("rle") instanceof List<?> rle) {
            int pos = 0;
            for (int i = 0; i + 1 < rle.size() && pos < b.length; i += 2) {
                int cnt = (int) num(rle, i), v = (int) num(rle, i + 1);
                for (int k = 0; k < cnt && pos < b.length; k++) b[pos++] = v;
            }
        }
        return new TerrainEvent(l(m, "t"), (int) num(o, 0), (int) num(o, 1), (int) num(o, 2), sx, sy, szz,
                Collections.unmodifiableList(pal), b);
    }

    private static int team(Map<String, Object> m) {
        return m.get("team") instanceof Number n ? n.intValue() : Relation.TEAM_UNKNOWN;
    }

    private static UUID uuid(Map<String, Object> m, String k) {
        String v = s(m, k);
        try { return v == null ? null : UUID.fromString(v); } catch (IllegalArgumentException e) { return null; }
    }
}
