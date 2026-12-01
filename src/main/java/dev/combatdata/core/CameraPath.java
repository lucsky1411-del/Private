package dev.combatdata.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A camera path for the 3D replay, like keyframes in a video editor: each key is a replay time and a camera pose.
 * Between keys the position follows a smooth Catmull-Rom curve and the angles turn the short way round.
 */
public final class CameraPath {
    public record Key(long t, double x, double y, double z, float yaw, float pitch) {
    }

    private final List<Key> keys = new ArrayList<>();

    /** Adds a key; a key at the same time is replaced. */
    public void add(Key k) {
        keys.removeIf(o -> o.t() == k.t());
        keys.add(k);
        keys.sort(Comparator.comparingLong(Key::t));
    }

    public void removeLast() {
        if (!keys.isEmpty()) keys.remove(keys.size() - 1);
    }

    public void clear() {
        keys.clear();
    }

    public List<Key> keys() {
        return List.copyOf(keys);
    }

    public boolean usable() {
        return keys.size() >= 2;
    }

    public long start() {
        return keys.isEmpty() ? 0 : keys.get(0).t();
    }

    public long end() {
        return keys.isEmpty() ? 0 : keys.get(keys.size() - 1).t();
    }

    /** Camera at time t; before the first key the first, after the last key the last. Null without keys. */
    public Key at(long t) {
        if (keys.isEmpty()) return null;
        if (t <= keys.get(0).t()) return keys.get(0);
        Key last = keys.get(keys.size() - 1);
        if (t >= last.t()) return last;
        int i = 0;
        while (i + 1 < keys.size() && keys.get(i + 1).t() <= t) i++;
        Key p1 = keys.get(i), p2 = keys.get(i + 1);
        Key p0 = i > 0 ? keys.get(i - 1) : p1, p3 = i + 2 < keys.size() ? keys.get(i + 2) : p2;
        double u = (t - p1.t()) / (double) Math.max(1, p2.t() - p1.t());
        return new Key(t, cr(p0.x(), p1.x(), p2.x(), p3.x(), u), cr(p0.y(), p1.y(), p2.y(), p3.y(), u),
                cr(p0.z(), p1.z(), p2.z(), p3.z(), u), Replay3D.angle(p1.yaw(), p2.yaw(), smooth(u)),
                (float) (p1.pitch() + (p2.pitch() - p1.pitch()) * smooth(u)));
    }

    private static double smooth(double u) {
        return u * u * (3 - 2 * u);
    }

    /** Catmull-Rom spline through p1 and p2. */
    static double cr(double p0, double p1, double p2, double p3, double u) {
        double u2 = u * u, u3 = u2 * u;
        return 0.5 * (2 * p1 + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u2 + (-p0 + 3 * p1 - 3 * p2 + p3) * u3);
    }
}
