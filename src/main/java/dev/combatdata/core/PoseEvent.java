package dev.combatdata.core;

import java.util.List;
import java.util.UUID;

/**
 * Full pose of every player in the fight for one client tick, ours included (SELF flag): what the 3D replay draws.
 * Recorded only during fights, like {@link PositionEvent}. Angles in degrees; swing is the arm swing progress 0..1;
 * health in half hearts, NaN if unknown; hurt: ticks of the red hurt flash left; useTicks: ticks the current item
 * has been used (eating, blocking, bow).
 */
public record PoseEvent(long t, int tick, List<Pose> players) implements Event {
    public static final int GROUND = 1, SNEAK = 2, SPRINT = 4, BLOCKING = 8, USING = 16, FALL_FLYING = 32,
            SWIMMING = 64, SELF = 128, OFFHAND_USE = 256, DEAD = 512, INVISIBLE = 1024;

    public record Pose(UUID id, String name, double x, double y, double z, float yaw, float pitch, float headYaw,
                       float bodyYaw, int flags, float swing, float health, int hurt, int useTicks) {
        public boolean has(int flag) {
            return (flags & flag) != 0;
        }
    }

    @Override
    public Event withT(long newT) {
        return new PoseEvent(newT, tick, players);
    }

    public Pose find(UUID id) {
        for (Pose p : players) if (p.id().equals(id)) return p;
        return null;
    }

    public Pose self() {
        for (Pose p : players) if (p.has(SELF)) return p;
        return null;
    }
}
