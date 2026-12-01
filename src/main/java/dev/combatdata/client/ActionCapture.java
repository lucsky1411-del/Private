package dev.combatdata.client;

import dev.combatdata.CombatDataClient;
import dev.combatdata.core.ActionEvent;
import dev.combatdata.core.ActionEvent.Action;
import dev.combatdata.core.Evidence;
import dev.combatdata.core.KitEvent;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Game-mode actions for every kit: pearls, potions, arrows, rods and wind charges (new projectiles with their owner),
 * crystals, totem pops and deaths (entity events), eating and drinking (use state), shield disables and
 * our inventory (kit). Works for us and for other players near the fight; the evidence says how each is known.
 */
public final class ActionCapture {
    /** Other players further away than this are not part of our fight. */
    private static final double FIGHT_RADIUS = 24;
    /** Only while a fight is going on (a player this close or a hit in the last few seconds), to skip lobbies. */
    private static final double NEAR = 16;
    private static final long FIGHT_MS = 10_000;
    private static final int KIT_EVERY_TICKS = 40;
    private static final long KIT_MIN_MS = 3000;
    /** Eating takes 32 ticks; a use this long or longer was most likely finished. */
    private static final int EAT_TICKS = 30;
    private static final int CRYSTAL_CLICK_TICKS = 6;
    private static final int SHIELD_WINDOW_TICKS = 3;

    private static final Set<Integer> SEEN = new HashSet<>();
    private static final Map<Integer, Use> USING = new HashMap<>();
    private static final Map<Integer, Integer> BLOCKING_SINCE = new HashMap<>();
    /** Our last axe attack per target entity id, client tick. */
    private static final Map<Integer, Integer> AXE_AT = new HashMap<>();
    private static Object level;
    private static int crystalClickTick = -100;
    private static int kitTick;
    private static long kitMs = Long.MIN_VALUE / 2;
    private static Map<String, Integer> lastKit = Map.of();
    private static boolean shieldCooldown;
    private static int selfFoodCount = -1;

    private record Use(String item, int startTick) {
    }

    private ActionCapture() {
    }

    public static void register() {
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClientSide()) Safe.run("действие по блоку", () -> onUseBlock(player, player.getItemInHand(hand), hit.getBlockPos()));
            return InteractionResult.PASS;
        });
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClientSide()) Safe.run("удар по сущности", () -> onAttackEntity(player, entity));
            return InteractionResult.PASS;
        });
    }

    private static boolean enabled() {
        return Recorder.active() && CombatDataClient.settings().recordActions;
    }

    private static void onUseBlock(Player player, ItemStack held, net.minecraft.core.BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled() || player != mc.player || mc.level == null) return;
        if (held.is(Items.END_CRYSTAL)) crystalClickTick = Recorder.tick();
        else if (held.is(Items.COBWEB)) self(mc.player, Action.COBWEB, "minecraft:cobweb", Double.NaN, Evidence.OBSERVED);
        if (mc.level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.RESPAWN_ANCHOR) && !held.is(Items.GLOWSTONE)) {
            // A click on an anchor without glowstone detonates it outside the nether; charge is not visible from here.
            self(mc.player, Action.ANCHOR, "minecraft:respawn_anchor", Double.NaN, Evidence.CALCULATED);
        }
    }

    private static void onAttackEntity(Player player, Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled() || player != mc.player) return;
        if ("minecraft:end_crystal".equals(Weapons.typeId(entity))) {
            self(mc.player, Action.CRYSTAL_BREAK, "minecraft:end_crystal", Double.NaN, Evidence.OBSERVED);
        } else if (entity instanceof Player && Weapons.of(player.getMainHandItem()) == dev.combatdata.core.Weapon.AXE) {
            AXE_AT.put(entity.getId(), Recorder.tick());
        }
    }

    /** Entity event from the server (ClientPacketListener.handleEntityEvent): 35 totem, 3 death. */
    public static void onEntityEvent(Entity e, byte id) {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled() || !(e instanceof Player p) || mc.player == null) return;
        if (p != mc.player && (p.distanceTo(mc.player) > FIGHT_RADIUS || !inFight(mc))) return;
        if (id == 35) add(mc, p, Action.TOTEM_POP, "minecraft:totem_of_undying", Double.NaN, Evidence.OBSERVED);
        else if (id == 3) add(mc, p, Action.DEATH, null, Double.NaN, Evidence.OBSERVED);
    }

    public static void tick(Minecraft mc) {
        LocalPlayer me = mc.player;
        if (me == null || mc.level == null) {
            reset();
            return;
        }
        if (level != mc.level) {
            reset();
            level = mc.level;
            // Entities already in the world when we arrive were not thrown in front of us.
            for (Entity e : mc.level.entitiesForRendering()) SEEN.add(e.getId());
            return;
        }
        if (!enabled()) return;
        boolean fight = inFight(mc);
        Set<Integer> present = new HashSet<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            present.add(e.getId());
            if (SEEN.add(e.getId()) && fight) onNewEntity(mc, e);
        }
        SEEN.retainAll(present);
        if (fight) {
            for (Player p : mc.level.players()) {
                if (p != me && (!p.isAlive() || p.distanceTo(me) > FIGHT_RADIUS)) continue;
                useState(mc, p);
                if (p != me) shieldState(mc, p);
            }
            selfShield(mc, me);
        }
        USING.keySet().retainAll(present);
        BLOCKING_SINCE.keySet().retainAll(present);
        if (++kitTick >= KIT_EVERY_TICKS) {
            kitTick = 0;
            kit(me);
        }
    }

    private static boolean inFight(Minecraft mc) {
        long now = Recorder.now(), last = Recorder.lastCombatMs();
        if (last <= now && now - last <= FIGHT_MS) return true;
        for (Player p : mc.level.players()) {
            if (p != mc.player && p.isAlive() && !p.isSpectator() && p.distanceTo(mc.player) <= NEAR) return true;
        }
        return false;
    }

    private static void onNewEntity(Minecraft mc, Entity e) {
        String type = Weapons.typeId(e);
        if (type == null) return;
        if (type.equals("minecraft:end_crystal")) {
            crystal(mc, e);
            return;
        }
        Action a = switch (type) {
            case "minecraft:ender_pearl" -> Action.PEARL;
            case "minecraft:splash_potion", "minecraft:lingering_potion" -> Action.SPLASH_POTION;
            case "minecraft:arrow", "minecraft:spectral_arrow" -> Action.ARROW;
            case "minecraft:fishing_bobber" -> Action.ROD;
            case "minecraft:wind_charge" -> Action.WIND_CHARGE;
            default -> null;
        };
        if (a == null || !(e instanceof Projectile proj)) return;
        // The owner id comes with the spawn packet, so the thrower is observed, not guessed.
        if (!(proj.getOwner() instanceof Player owner)) return;
        if (owner != mc.player && owner.distanceTo(mc.player) > FIGHT_RADIUS) return;
        add(mc, owner, a, type, Double.NaN, Evidence.OBSERVED);
    }

    /** Crystals have no owner: ours when we clicked with one just before, else the nearest other player (a guess). */
    private static void crystal(Minecraft mc, Entity e) {
        LocalPlayer me = mc.player;
        double mine = e.distanceToSqr(me);
        if (Recorder.tick() - crystalClickTick <= CRYSTAL_CLICK_TICKS && mine <= 36) {
            self(me, Action.CRYSTAL_PLACE, "minecraft:end_crystal", Double.NaN, Evidence.OBSERVED);
            crystalClickTick = -100;
            return;
        }
        Player best = null;
        double bd = 49;
        for (Player p : mc.level.players()) {
            if (p == me || !p.isAlive()) continue;
            double d = e.distanceToSqr(p);
            if (d < bd) {
                bd = d;
                best = p;
            }
        }
        if (best != null && best.distanceTo(me) <= FIGHT_RADIUS) add(mc, best, Action.CRYSTAL_PLACE, "minecraft:end_crystal", Double.NaN, Evidence.ESTIMATED);
    }

    /** Eating and drinking: the use state of other players is synced, but not whether they finished. */
    private static void useState(Minecraft mc, Player p) {
        String using = p.isUsingItem() ? Weapons.id(p.getUseItem()) : null;
        Use prev = USING.get(p.getId());
        boolean food = using != null && (using.endsWith("golden_apple") || using.equals("minecraft:potion"));
        if (prev != null && (using == null || !using.equals(prev.item()))) {
            USING.remove(p.getId());
            int held = Recorder.tick() - prev.startTick();
            boolean apple = prev.item().endsWith("golden_apple");
            if (p == mc.player) {
                // Our own: the item count dropping is direct proof the use finished.
                int now = countOf(mc.player.getInventory(), prev.item());
                if (selfFoodCount >= 0 && now < selfFoodCount) {
                    self(mc.player, apple ? Action.GAPPLE : Action.DRINK, prev.item(), held, Evidence.OBSERVED);
                }
                selfFoodCount = -1;
            } else if (held >= EAT_TICKS) {
                add(mc, p, apple ? Action.GAPPLE : Action.DRINK, prev.item(), held, Evidence.ESTIMATED);
            }
        }
        if (food && !USING.containsKey(p.getId())) {
            USING.put(p.getId(), new Use(using, Recorder.tick()));
            if (p == mc.player) selfFoodCount = countOf(mc.player.getInventory(), using);
        }
    }

    /** Their shield dropped right after our axe hit: disabled. The cause is inferred from timing. */
    private static void shieldState(Minecraft mc, Player p) {
        int id = p.getId();
        if (p.isBlocking()) {
            BLOCKING_SINCE.putIfAbsent(id, Recorder.tick());
            return;
        }
        if (BLOCKING_SINCE.remove(id) == null) return;
        Integer axe = AXE_AT.get(id);
        if (axe != null && Recorder.tick() - axe <= SHIELD_WINDOW_TICKS) {
            AXE_AT.remove(id);
            self(mc.player, Action.SHIELD_DISABLED, Weapons.id(mc.player.getMainHandItem()), Double.NaN, Evidence.CALCULATED);
        }
    }

    /** Our shield on cooldown is the server telling us it was disabled. */
    private static void selfShield(Minecraft mc, LocalPlayer me) {
        ItemStack shield = me.getOffhandItem().is(Items.SHIELD) ? me.getOffhandItem()
                : me.getMainHandItem().is(Items.SHIELD) ? me.getMainHandItem() : null;
        boolean cd = shield != null && me.getCooldowns().isOnCooldown(shield);
        if (cd && !shieldCooldown) {
            Player by = nearestOther(mc);
            if (by != null) add(mc, by, Action.SHIELD_DISABLED, "minecraft:shield", Double.NaN, Evidence.OBSERVED);
        }
        shieldCooldown = cd;
    }

    private static Player nearestOther(Minecraft mc) {
        Player best = null;
        double bd = FIGHT_RADIUS * FIGHT_RADIUS;
        for (Player p : mc.level.players()) {
            if (p == mc.player || !p.isAlive()) continue;
            double d = p.distanceToSqr(mc.player);
            if (d < bd) {
                bd = d;
                best = p;
            }
        }
        return best;
    }

    private static void kit(LocalPlayer me) {
        Inventory inv = me.getInventory();
        Map<String, Integer> items = new TreeMap<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            items.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount(), Integer::sum);
        }
        long now = Recorder.now();
        if (now < kitMs) {
            // The buffer was saved or reset: its clock restarted and the last snapshot is gone with it.
            lastKit = Map.of();
            kitMs = Long.MIN_VALUE / 2;
        }
        if (items.isEmpty() || items.equals(lastKit) || now - kitMs < KIT_MIN_MS) return;
        // Only a changed set of items (or a big count change) is a new kit; using up one potion is not.
        if (sameKind(items, lastKit) && now - kitMs < 30_000) return;
        lastKit = Map.copyOf(items);
        kitMs = now;
        Recorder.add(new KitEvent(now, lastKit));
    }

    private static boolean sameKind(Map<String, Integer> a, Map<String, Integer> b) {
        if (!a.keySet().equals(b.keySet())) return false;
        for (Map.Entry<String, Integer> e : a.entrySet()) {
            int o = b.getOrDefault(e.getKey(), 0);
            if (Math.abs(e.getValue() - o) > Math.max(4, o / 2)) return false;
        }
        return true;
    }

    private static int countOf(Inventory inv, String id) {
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && id.equals(Weapons.id(s))) n += s.getCount();
        }
        return n;
    }

    private static void self(LocalPlayer me, Action a, String item, double value, Evidence ev) {
        Recorder.add(new ActionEvent(Recorder.now(), Recorder.tick(), a, true, me.getUUID(), me.getName().getString(), item, value, ev));
    }

    private static void add(Minecraft mc, Player p, Action a, String item, double value, Evidence ev) {
        boolean self = p == mc.player;
        UUID id = p.getUUID();
        Recorder.add(new ActionEvent(Recorder.now(), Recorder.tick(), a, self, id, p.getName().getString(), item, value, ev));
    }

    public static void reset() {
        SEEN.clear();
        USING.clear();
        BLOCKING_SINCE.clear();
        AXE_AT.clear();
        level = null;
        shieldCooldown = false;
        selfFoodCount = -1;
        lastKit = Map.of();
        kitMs = Long.MIN_VALUE / 2;
    }
}
