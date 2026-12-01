package dev.combatdata.client;

import dev.combatdata.CombatDataClient;
import dev.combatdata.core.BlockChangeEvent;
import dev.combatdata.core.EquipEvent;
import dev.combatdata.core.InventoryEvent;
import dev.combatdata.core.PoseEvent;
import dev.combatdata.core.TerrainEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/**
 * Everything the 3D replay needs, recorded during fights: every player's full pose each tick, their equipment when
 * it changes, a snapshot of the blocks around the fight and the block changes after it.
 */
public final class PoseCapture {
    private static final long FIGHT_MS = 5000;
    private static final double NEAR = 6.0, RADIUS = 24.0;
    /** Box of blocks around the fight: 33 x 21 x 33 (8 below the feet, 12 above). */
    private static final int HR = 16, DOWN = 8, UP = 12;
    /** A new snapshot when the fight moved this far from the box center, or after this long. */
    private static final double RECENTER = 9;
    private static final long SNAPSHOT_MS = 60_000;
    private static final int CHANGE_EVERY_TICKS = 5;
    private static final int MAX_CHANGES = 2000;

    private static final Map<UUID, List<String>> EQUIP = new HashMap<>();
    private static long lastT = Long.MIN_VALUE;
    private static List<String> lastInv;
    private static int lastSel = -1;
    private static boolean wasFight;

    private static BlockState[] box;
    private static int bx, by, bz, sx, sy, sz;
    private static long boxT;
    private static Object boxLevel;
    private static int changeTick;

    private PoseCapture() {
    }

    public static void tick(Minecraft mc) {
        LocalPlayer me = mc.player;
        if (!Recorder.active() || me == null || mc.level == null || !CombatDataClient.settings().recordPositions) {
            wasFight = false;
            return;
        }
        long now = Recorder.now(), last = Recorder.lastCombatMs();
        if (now < lastT) {
            // The buffer was saved or reset: start the equipment and terrain over in the new buffer.
            EQUIP.clear();
            box = null;
            lastInv = null;
        }
        boolean fight = last <= now && now - last <= FIGHT_MS;
        List<Player> players = new ArrayList<>();
        players.add(me);
        for (Player o : mc.level.players()) {
            if (o == me || o.isSpectator()) continue;
            double d = o.distanceTo(me);
            if (d > RADIUS) continue;
            if (d <= NEAR && o.isAlive()) fight = true;
            players.add(o);
        }
        if (!fight) {
            wasFight = false;
            // A full snapshot again at the start of the next fight, even if nothing changed in between.
            lastInv = null;
            return;
        }
        lastT = now;
        List<PoseEvent.Pose> poses = new ArrayList<>(players.size());
        for (Player p : players) {
            poses.add(pose(p, p == me));
            equip(now, p);
        }
        Recorder.add(new PoseEvent(now, Recorder.tick(), List.copyOf(poses)));
        inventory(me, now);
        terrain(mc, now, !wasFight);
        wasFight = true;
    }

    private static PoseEvent.Pose pose(Player p, boolean self) {
        int f = 0;
        if (p.onGround()) f |= PoseEvent.GROUND;
        if (p.isCrouching()) f |= PoseEvent.SNEAK;
        if (p.isSprinting()) f |= PoseEvent.SPRINT;
        if (p.isBlocking()) f |= PoseEvent.BLOCKING;
        if (p.isUsingItem()) f |= PoseEvent.USING;
        if (p.isUsingItem() && p.getUsedItemHand() == InteractionHand.OFF_HAND) f |= PoseEvent.OFFHAND_USE;
        if (p.isFallFlying()) f |= PoseEvent.FALL_FLYING;
        if (p.isVisuallySwimming()) f |= PoseEvent.SWIMMING;
        if (self) f |= PoseEvent.SELF;
        if (p.isDeadOrDying()) f |= PoseEvent.DEAD;
        if (p.isInvisible()) f |= PoseEvent.INVISIBLE;
        return new PoseEvent.Pose(p.getUUID(), p.getName().getString(), p.getX(), p.getY(), p.getZ(), p.getYRot(),
                p.getXRot(), p.yHeadRot, p.yBodyRot, f, p.getAttackAnim(1.0f), p.getHealth(), p.hurtTime,
                p.isUsingItem() ? p.getTicksUsingItem() : 0);
    }

    private static void equip(long now, Player p) {
        List<String> items = Arrays.asList(id(p.getMainHandItem()), id(p.getOffhandItem()),
                id(p.getItemBySlot(EquipmentSlot.HEAD)), id(p.getItemBySlot(EquipmentSlot.CHEST)),
                id(p.getItemBySlot(EquipmentSlot.LEGS)), id(p.getItemBySlot(EquipmentSlot.FEET)));
        if (items.equals(EQUIP.get(p.getUUID()))) return;
        EQUIP.put(p.getUUID(), items);
        Recorder.add(new EquipEvent(now, p.getUUID(), Collections.unmodifiableList(new ArrayList<>(items))));
    }

    /** Our full inventory when anything in it (or the slot in hand) changed since the last tick. */
    private static void inventory(Player me, long now) {
        var inv = me.getInventory();
        int n = Math.min(InventoryEvent.SIZE, inv.getContainerSize());
        List<String> slots = new ArrayList<>(InventoryEvent.SIZE);
        for (int i = 0; i < InventoryEvent.SIZE; i++) {
            ItemStack s = i < n ? inv.getItem(i) : ItemStack.EMPTY;
            if (s.isEmpty()) {
                slots.add(null);
                continue;
            }
            int dmg = s.isDamageableItem() && s.getMaxDamage() > 0 ? (int) Math.round(100.0 * s.getDamageValue() / s.getMaxDamage()) : -1;
            slots.add(InventoryEvent.format(Weapons.id(s), s.hasFoil(), s.getCount(), dmg));
        }
        int sel = inv.getSelectedSlot();
        if (slots.equals(lastInv) && sel == lastSel) return;
        lastInv = slots;
        lastSel = sel;
        Recorder.add(new InventoryEvent(now, sel, Collections.unmodifiableList(slots)));
    }

    private static String id(ItemStack s) {
        String id = Weapons.id(s);
        return id == null ? null : s.hasFoil() ? id + "+" : id;
    }

    /** A snapshot at the start of a fight or when it moved away; otherwise the changes every few ticks. */
    private static void terrain(Minecraft mc, long now, boolean fightStarted) {
        LocalPlayer me = mc.player;
        BlockPos at = me.blockPosition();
        boolean moved = box != null && (Math.abs(at.getX() - (bx + HR)) > RECENTER || Math.abs(at.getZ() - (bz + HR)) > RECENTER
                || Math.abs(at.getY() - (by + DOWN)) > RECENTER);
        if (box == null || boxLevel != mc.level || moved || now - boxT > SNAPSHOT_MS || (fightStarted && now - boxT > 5000)) {
            snapshot(mc, now, at);
            return;
        }
        if (++changeTick < CHANGE_EVERY_TICKS) return;
        changeTick = 0;
        List<BlockChangeEvent.Change> ch = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    int i = (y * sz + z) * sx + x;
                    BlockState s = mc.level.getBlockState(pos.set(bx + x, by + y, bz + z));
                    if (s == box[i]) continue;
                    box[i] = s;
                    if (ch.size() < MAX_CHANGES) ch.add(new BlockChangeEvent.Change(bx + x, by + y, bz + z, s.isAir() ? null : BlockStateParser.serialize(s)));
                }
            }
        }
        if (!ch.isEmpty()) Recorder.add(new BlockChangeEvent(now, List.copyOf(ch)));
    }

    private static void snapshot(Minecraft mc, long now, BlockPos at) {
        bx = at.getX() - HR;
        by = at.getY() - DOWN;
        bz = at.getZ() - HR;
        sx = sz = HR * 2 + 1;
        sy = DOWN + UP + 1;
        box = new BlockState[sx * sy * sz];
        boxT = now;
        boxLevel = mc.level;
        changeTick = 0;
        Map<BlockState, Integer> index = new HashMap<>();
        List<String> palette = new ArrayList<>();
        palette.add("minecraft:air");
        int[] blocks = new int[box.length];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    int i = (y * sz + z) * sx + x;
                    BlockState s = mc.level.getBlockState(pos.set(bx + x, by + y, bz + z));
                    box[i] = s;
                    if (s.isAir()) continue;
                    Integer p = index.get(s);
                    if (p == null) {
                        p = palette.size();
                        palette.add(BlockStateParser.serialize(s));
                        index.put(s, p);
                    }
                    blocks[i] = p;
                }
            }
        }
        Recorder.add(new TerrainEvent(now, bx, by, bz, sx, sy, sz, List.copyOf(palette), blocks));
    }

    public static void reset() {
        EQUIP.clear();
        box = null;
        boxLevel = null;
        lastInv = null;
        wasFight = false;
    }
}
