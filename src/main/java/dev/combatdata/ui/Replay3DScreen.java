package dev.combatdata.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.authlib.GameProfile;
import dev.combatdata.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static dev.combatdata.core.Lang.t;

/**
 * Full-screen 3D replay of a recording: the players with their skins, armor and items over the recorded blocks,
 * seen from a player's eyes, from behind them, from a free camera or orbiting the fight. Timeline with hits, actions
 * and rounds; hitboxes, aim rays and a panel that says where each value comes from.
 */
public final class Replay3DScreen extends Screen {
    private enum Cam { FIRST, THIRD, FREE, ORBIT }

    private static final String[] SPEEDS = {"0.1x", "0.25x", "0.5x", "1x", "2x", "4x"};
    // Speed index 3 is 1x.
    private static final double[] SPEED = {0.1, 0.25, 0.5, 1, 2, 4};
    private static final long SKIP_MS = 5000, TICK_MS = 50, MOMENT_MS = 1500, RAY_MS = 350;
    private static final int BAR_H = 22, MAX_BLOCKS = 12_000;

    private final Screen parent;
    private final Replay3D model;
    private final List<Ui.Target> targets = new ArrayList<>();
    private final Map<String, BlockState> stateCache = new HashMap<>();
    private final Map<String, ItemStack> itemCache = new HashMap<>();
    private final Map<UUID, PlayerSkin> skins = new ConcurrentHashMap<>();
    private final Set<UUID> skinRequested = new HashSet<>();
    private Map<Long, String> shownBlocks;
    private List<Replay3DState.BlockDraw> blockDraws = List.of();

    private long time;
    private boolean playing, scrubbing, dragging, hud = true, hitboxes = true, aimRays = true;
    private int speed = 3;
    private long lastNs;
    private Cam cam = Cam.THIRD;
    private UUID follow;
    private double freeX, freeY, freeZ;
    private float freeYaw, freePitch = 20, orbitYaw = 30, orbitPitch = 35, thirdYaw, thirdPitch = 15, fov = 70;
    private double orbitDist = 9, thirdDist = 4;
    private double lastMx, lastMy;
    private float sensitivity = 0.4f;
    private int sx, sw, sy;

    public Replay3DScreen(Screen parent, Recording rec, long startT) {
        super(Component.literal("Combat Data 3D"));
        this.parent = parent;
        this.model = new Replay3D(rec);
        follow = model.self();
        // The player's own settings: field of view; textures come from the active resource packs anyway.
        var opts = Minecraft.getInstance().options;
        fov = opts.fov().get();
        sensitivity = (float) (0.15 + opts.sensitivity().get() * 0.6);
        time = model.empty() ? 0 : Math.max(model.start(), Math.min(model.end(), startT));
        double[] c = model.center(time);
        freeX = c[0];
        freeY = c[1] + 4;
        freeZ = c[2] - 6;
    }

    /** True when the recording has data for the 3D replay (made with this version or newer). */
    public static boolean available(Recording r) {
        if (r == null) return false;
        for (Event e : r.events()) if (e instanceof PoseEvent) return true;
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        // Sky behind the 3D view instead of the dimmed menu background.
        g.fillGradient(0, 0, width, height, 0xFF6F9FDF, 0xFFB9D3F2);
    }

    // ---------------------------------------------------------------- frame

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        targets.clear();
        Ui ui = new Ui(g, font, mouseX, mouseY, targets, 0);
        if (model.empty()) {
            ui.textCenter(t("В этой записи нет данных для 3D-повтора (записана старой версией или без позиций).",
                    "This recording has no data for the 3D replay (made with an older version or without positions).",
                    "Diese Aufnahme hat keine Daten für das 3D-Replay (ältere Version oder ohne Positionen)."), width / 2, height / 2 - 10, Theme.TEXT_STRONG);
            ui.button(width / 2 - 40, height / 2 + 6, 80, 16, t("Назад", "Back", "Zurück"), Ui.Kind.SECONDARY, true, this::onClose);
            return;
        }
        long now = System.nanoTime();
        double dt = lastNs == 0 ? 0 : Math.min(0.1, (now - lastNs) / 1e9);
        lastNs = now;
        if (playing) {
            time = model.advance(time, Math.max(0, Math.round(dt * 1000 * SPEED[speed])));
            if (time >= model.end()) playing = false;
        }
        moveFree(dt);
        double[] camPos = new double[3];
        float[] camRot = new float[2];
        camera(camPos, camRot);
        List<AvatarRenderState> avatars = new ArrayList<>();
        List<Replay3DState.Line> lines = new ArrayList<>();
        for (UUID id : model.playersAt(time)) {
            PoseEvent.Pose p = model.poseAt(id, time);
            if (p == null) continue;
            boolean hidden = cam == Cam.FIRST && id.equals(follow);
            if (!hidden) {
                AvatarRenderState a = avatar(id, p);
                // The followed player's health is in the list on the left; its tag would sit right in front of the camera.
                if ((cam == Cam.THIRD && id.equals(follow)) || cam == Cam.FIRST) a.nameTag = null;
                avatars.add(a);
            }
            if (hitboxes && !hidden) hitbox(lines, p, id.equals(model.self()) ? 0xFF55FF55 : id.equals(follow) ? 0xFFFFD050 : 0xFFFF5555);
            if (aimRays && !hidden) look(lines, p);
        }
        attackRays(lines);
        g.guiRenderState.submitPicturesInPictureState(new Replay3DState(0, 0, width, height, null,
                new Replay3DState.Scene(camPos[0], camPos[1], camPos[2], camRot[0], camRot[1], fov, avatars, blocks(), lines)));
        if (hud) hud(ui);
        else ui.text(t("H — показать интерфейс", "H — show interface", "H — Oberfläche zeigen"), 6, 6, 0xC0FFFFFF);
        ui.drawTip(width, height);
    }

    private void camera(double[] pos, float[] rot) {
        PoseEvent.Pose f = follow == null ? null : model.poseAt(follow, time);
        switch (cam) {
            case FIRST -> {
                if (f != null) {
                    pos[0] = f.x();
                    pos[1] = f.y() + (f.has(PoseEvent.SNEAK) ? 1.27 : 1.62);
                    pos[2] = f.z();
                    rot[0] = f.yaw();
                    rot[1] = f.pitch();
                    return;
                }
                orbit(pos, rot);
            }
            case THIRD -> {
                if (f != null) {
                    float yaw = f.yaw() + thirdYaw, pitch = Mth.clamp(thirdPitch, -80, 85);
                    Vec3 look = look(yaw, pitch);
                    double ey = f.y() + 1.62;
                    pos[0] = f.x() - look.x * thirdDist;
                    pos[1] = ey - look.y * thirdDist;
                    pos[2] = f.z() - look.z * thirdDist;
                    rot[0] = yaw;
                    rot[1] = pitch;
                    return;
                }
                orbit(pos, rot);
            }
            case FREE -> {
                pos[0] = freeX;
                pos[1] = freeY;
                pos[2] = freeZ;
                rot[0] = freeYaw;
                rot[1] = freePitch;
            }
            case ORBIT -> orbit(pos, rot);
        }
    }

    private void orbit(double[] pos, float[] rot) {
        double[] c = model.center(time);
        Vec3 look = look(orbitYaw, orbitPitch);
        pos[0] = c[0] - look.x * orbitDist;
        pos[1] = c[1] + 1 - look.y * orbitDist;
        pos[2] = c[2] - look.z * orbitDist;
        rot[0] = orbitYaw;
        rot[1] = orbitPitch;
    }

    static Vec3 look(float yaw, float pitch) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        return new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
    }

    /** WASD moves the free camera, E/Q up and down, Ctrl faster. */
    private void moveFree(double dt) {
        if (cam != Cam.FREE || dt <= 0) return;
        var win = minecraft.getWindow();
        double speedBps = (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_CONTROL) ? 20 : 6) * dt;
        double yaw = Math.toRadians(freeYaw);
        double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -fz, rz = fx;
        double mx = 0, my = 0, mz = 0;
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_W)) { mx += fx; mz += fz; }
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_S)) { mx -= fx; mz -= fz; }
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_D)) { mx -= rx; mz -= rz; }
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_A)) { mx += rx; mz += rz; }
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_E)) my += 1;
        if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_Q)) my -= 1;
        freeX += mx * speedBps;
        freeY += my * speedBps;
        freeZ += mz * speedBps;
    }

    // ---------------------------------------------------------------- players

    private AvatarRenderState avatar(UUID id, PoseEvent.Pose p) {
        AvatarRenderState a = new AvatarRenderState();
        boolean sneak = p.has(PoseEvent.SNEAK), swim = p.has(PoseEvent.SWIMMING), fly = p.has(PoseEvent.FALL_FLYING);
        a.entityType = EntityType.PLAYER;
        a.x = p.x();
        a.y = p.y();
        a.z = p.z();
        a.ageInTicks = time / 50f;
        a.boundingBoxWidth = 0.6f;
        a.boundingBoxHeight = sneak ? 1.5f : swim || fly ? 0.6f : 1.8f;
        a.eyeHeight = sneak ? 1.27f : 1.62f;
        a.lightCoords = 0xF000F0;
        a.shadowRadius = 0;
        a.bodyRot = p.bodyYaw();
        a.yRot = Mth.wrapDegrees(p.headYaw() - p.bodyYaw());
        a.xRot = p.pitch();
        a.walkAnimationPos = model.walkPos(id, time);
        a.walkAnimationSpeed = model.walkSpeed(id, time);
        a.wornHeadAnimationPos = a.walkAnimationPos;
        a.pose = fly ? Pose.FALL_FLYING : swim ? Pose.SWIMMING : sneak ? Pose.CROUCHING : Pose.STANDING;
        a.isCrouching = sneak;
        a.isFallFlying = fly;
        a.isVisuallySwimming = swim;
        a.swimAmount = swim ? 1 : 0;
        a.hasRedOverlay = p.hurt() > 0 || p.has(PoseEvent.DEAD);
        a.deathTime = p.has(PoseEvent.DEAD) ? 12 : 0;
        a.attackTime = p.swing();
        a.mainArm = HumanoidArm.RIGHT;
        a.attackArm = HumanoidArm.RIGHT;
        a.isUsingItem = p.has(PoseEvent.USING);
        a.useItemHand = p.has(PoseEvent.OFFHAND_USE) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        a.ticksUsingItem = p.useTicks();
        List<String> eq = model.equipAt(id, time);
        ItemStack main = item(eq, EquipEvent.MAIN), off = item(eq, EquipEvent.OFF);
        a.rightHandItemStack = main;
        a.leftHandItemStack = off;
        var resolver = minecraft.getItemModelResolver();
        resolver.updateForTopItem(a.rightHandItemState, main, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, null, null, 0);
        resolver.updateForTopItem(a.leftHandItemState, off, ItemDisplayContext.THIRD_PERSON_LEFT_HAND, null, null, 0);
        a.rightArmPose = armPose(p, main, InteractionHand.MAIN_HAND);
        a.leftArmPose = armPose(p, off, InteractionHand.OFF_HAND);
        a.headEquipment = item(eq, EquipEvent.HEAD);
        a.chestEquipment = item(eq, EquipEvent.CHEST);
        a.legsEquipment = item(eq, EquipEvent.LEGS);
        a.feetEquipment = item(eq, EquipEvent.FEET);
        a.skin = skin(id);
        String name = p.name() != null ? p.name() : model.name(id);
        a.nameTag = Component.literal(name + (Float.isFinite(p.health()) ? "  " + Fmt.num(p.health() / 2.0, 1) + "❤" : ""));
        a.nameTagAttachment = new Vec3(0, a.boundingBoxHeight + 0.35, 0);
        return a;
    }

    private static HumanoidModel.ArmPose armPose(PoseEvent.Pose p, ItemStack s, InteractionHand hand) {
        if (s.isEmpty()) return HumanoidModel.ArmPose.EMPTY;
        boolean usingThis = p.has(PoseEvent.USING) && (hand == InteractionHand.OFF_HAND) == p.has(PoseEvent.OFFHAND_USE);
        if (usingThis || (p.has(PoseEvent.BLOCKING) && s.getUseAnimation() == ItemUseAnimation.BLOCK)) {
            ItemUseAnimation anim = s.getUseAnimation();
            if (anim == ItemUseAnimation.BLOCK) return HumanoidModel.ArmPose.BLOCK;
            if (anim == ItemUseAnimation.BOW) return HumanoidModel.ArmPose.BOW_AND_ARROW;
            if (anim == ItemUseAnimation.CROSSBOW) return HumanoidModel.ArmPose.CROSSBOW_CHARGE;
            if (anim == ItemUseAnimation.TRIDENT) return HumanoidModel.ArmPose.THROW_TRIDENT;
        }
        return HumanoidModel.ArmPose.ITEM;
    }

    private ItemStack item(List<String> eq, int slot) {
        String id = slot < eq.size() ? eq.get(slot) : null;
        if (id == null) return ItemStack.EMPTY;
        return itemCache.computeIfAbsent(id, k -> {
            boolean foil = k.endsWith("+");
            String raw = foil ? k.substring(0, k.length() - 1) : k;
            Identifier rid = Identifier.tryParse(raw);
            Item it = rid == null ? null : BuiltInRegistries.ITEM.getValue(rid);
            if (it == null) return ItemStack.EMPTY;
            ItemStack s = new ItemStack(it);
            if (foil) s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            return s;
        });
    }

    /** Skin from the server's player list when they are online, else fetched from Mojang once; Steve/Alex meanwhile. */
    private PlayerSkin skin(UUID id) {
        PlayerSkin s = skins.get(id);
        if (s != null) return s;
        if (minecraft.getConnection() != null) {
            PlayerInfo info = minecraft.getConnection().getPlayerInfo(id);
            if (info != null) return info.getSkin();
        }
        if (skinRequested.add(id)) {
            CompletableFuture.supplyAsync(() -> minecraft.services().sessionService().fetchProfile(id, false))
                    .thenCompose(r -> {
                        GameProfile gp = r == null ? null : r.profile();
                        return gp == null ? CompletableFuture.completedFuture(Optional.<PlayerSkin>empty()) : minecraft.getSkinManager().get(gp);
                    })
                    .thenAccept(o -> o.ifPresent(v -> skins.put(id, v)))
                    .exceptionally(e -> null);
        }
        return DefaultPlayerSkin.get(id);
    }

    // ---------------------------------------------------------------- blocks and lines

    private List<Replay3DState.BlockDraw> blocks() {
        Map<Long, String> m = model.blocksAt(time);
        if (m == shownBlocks) return blockDraws;
        shownBlocks = m;
        Map<Long, BlockState> states = new HashMap<>(m.size() * 2);
        for (Map.Entry<Long, String> e : m.entrySet()) {
            BlockState s = state(e.getValue());
            if (s != null && !s.isAir()) states.put(e.getKey(), s);
        }
        List<Replay3DState.BlockDraw> out = new ArrayList<>();
        for (Map.Entry<Long, BlockState> e : states.entrySet()) {
            long k = e.getKey();
            int x = Replay3D.keyX(k), y = Replay3D.keyY(k), z = Replay3D.keyZ(k);
            int faces = 0;
            for (Direction d : Direction.values()) {
                BlockState n = states.get(Replay3D.key(x + d.getStepX(), y + d.getStepY(), z + d.getStepZ()));
                if (n == null || !n.isSolidRender()) faces |= 1 << d.ordinal();
            }
            if (faces != 0) out.add(new Replay3DState.BlockDraw(e.getValue(), x, y, z, faces));
            if (out.size() >= MAX_BLOCKS) break;
        }
        blockDraws = out;
        return out;
    }

    private BlockState state(String s) {
        return stateCache.computeIfAbsent(s, k -> {
            try {
                return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, k, false).blockState();
            } catch (Exception e) {
                return null;
            }
        });
    }

    private static void hitbox(List<Replay3DState.Line> out, PoseEvent.Pose p, int color) {
        double h = p.has(PoseEvent.SNEAK) ? 1.5 : 1.8, w = 0.3;
        double x0 = p.x() - w, x1 = p.x() + w, y0 = p.y(), y1 = p.y() + h, z0 = p.z() - w, z1 = p.z() + w;
        double[][] c = {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}, {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}};
        int[][] e = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        for (int[] k : e) out.add(new Replay3DState.Line(c[k[0]][0], c[k[0]][1], c[k[0]][2], c[k[1]][0], c[k[1]][1], c[k[1]][2], color));
    }

    /** Where a player looks: 3 blocks along the view, the vanilla attack range. */
    private static void look(List<Replay3DState.Line> out, PoseEvent.Pose p) {
        double ey = p.y() + (p.has(PoseEvent.SNEAK) ? 1.27 : 1.62);
        Vec3 l = look(p.yaw(), p.pitch());
        out.add(new Replay3DState.Line(p.x(), ey, p.z(), p.x() + l.x * 3, ey + l.y * 3, p.z() + l.z * 3, 0xC0FFFFFF));
    }

    /** Each attack for a moment: a line from the attacker's eyes to the target, green hit, red miss/taken. */
    private void attackRays(List<Replay3DState.Line> out) {
        UUID me = model.self();
        if (me == null) return;
        for (AttackEvent a : model.attacks()) {
            if (a.t() > time || time - a.t() > RAY_MS) continue;
            ray(out, me, a.target(), a.outcome() == Outcome.HIT_CONFIRMED ? 0xFF40FF40 : a.outcome() == Outcome.MISS ? 0xFFFF9030 : 0xFFAAAAAA);
        }
        for (IncomingHitEvent h : model.incoming()) {
            if (h.t() > time || time - h.t() > RAY_MS || h.attacker() == null) continue;
            ray(out, h.attacker(), me, 0xFFFF4040);
        }
    }

    private void ray(List<Replay3DState.Line> out, UUID from, UUID to, int color) {
        PoseEvent.Pose a = model.poseAt(from, time), b = to == null ? null : model.poseAt(to, time);
        if (a == null || b == null) return;
        out.add(new Replay3DState.Line(a.x(), a.y() + 1.62, a.z(), b.x(), b.y() + 1.1, b.z(), color));
    }

    // ---------------------------------------------------------------- HUD

    private void hud(Ui ui) {
        var g = ui.g;
        // Top left: what is shown.
        String title = "3D-Replay · " + camName() + (follow != null && cam != Cam.FREE && cam != Cam.ORBIT ? " · " + model.name(follow) : "");
        int tw = font.width(title) + 10;
        Draw.round(g, 4, 4, tw, 14, 3, 0xB0000000);
        ui.text(title, 9, 7, 0xFFFFFFFF);
        players(ui, 4, 22);
        moment(ui);
        if (!model.hasTerrain()) {
            String n = t("Блоки не записаны: видны только игроки", "Blocks not recorded: only players are shown", "Blöcke nicht aufgenommen: nur Spieler sichtbar");
            Draw.round(g, width / 2 - font.width(n) / 2 - 5, 4, font.width(n) + 10, 14, 3, 0xB0000000);
            ui.textCenter(n, width / 2, 7, 0xFFFFD070);
        }
        // Bottom: buttons, then the timeline. Buttons that do not fit are left out (keys still work).
        int y = height - BAR_H - 18;
        Draw.round(g, 0, y - 4, width, BAR_H + 22, 0, 0xC0000000);
        int x = 6;
        ui.button(x, y, 18, 16, "⏮", Ui.Kind.GHOST, true, () -> round(-1));
        x += 20;
        ui.button(x, y, 16, 16, "‹", Ui.Kind.GHOST, true, () -> step(-1));
        x += 18;
        ui.button(x, y, 20, 16, playing ? "II" : "▶", Ui.Kind.SECONDARY, true, this::togglePlay);
        x += 22;
        ui.button(x, y, 16, 16, "›", Ui.Kind.GHOST, true, () -> step(1));
        x += 18;
        ui.button(x, y, 18, 16, "⏭", Ui.Kind.GHOST, true, () -> round(1));
        x += 24;
        String back = t("Назад", "Back", "Zurück");
        int right = width - 6 - ui.buttonWidth(back);
        ui.button(right, y, ui.buttonWidth(back), 16, back, Ui.Kind.GHOST, true, this::onClose);
        right -= 8;
        String spd = t("Скорость ", "Speed ", "Tempo ") + SPEEDS[speed];
        x = place(ui, x, y, right, spd, Ui.Kind.SECONDARY, () -> speed = (speed + 1) % SPEEDS.length);
        x = place(ui, x, y, right, t("Камера: ", "Camera: ", "Kamera: ") + camName(), Ui.Kind.SECONDARY, this::nextCam);
        x = place(ui, x, y, right, t("Игрок ›", "Player ›", "Spieler ›"), Ui.Kind.GHOST, this::nextPlayer);
        String hb = t("Хитбоксы", "Hitboxes", "Hitboxen"), ar = t("Лучи", "Rays", "Strahlen");
        if (x + font.width(hb) + font.width(ar) + 28 <= right) {
            ui.chip(x, y + 2, font.width(hb) + 12, hb, hitboxes, () -> hitboxes = !hitboxes);
            x += font.width(hb) + 16;
            ui.chip(x, y + 2, font.width(ar) + 12, ar, aimRays, () -> aimRays = !aimRays);
        }
        timeline(ui, 6, height - BAR_H + 2, width - 12);
        String keys = t("пробел ▶ · ←/→ 5 с · ,/. тик · [ ] скорость · N/M раунд · C камера · V игрок · WASD/E/Q свободная · мышь: поворот · колесо: зум · O/J/H",
                "space ▶ · ←/→ 5 s · ,/. tick · [ ] speed · N/M round · C camera · V player · WASD/E/Q free cam · drag: look · wheel: zoom · O/J/H",
                "Leertaste ▶ · ←/→ 5 s · ,/. Tick · [ ] Tempo · N/M Runde · C Kamera · V Spieler · WASD/E/Q frei · Ziehen: Blick · Mausrad: Zoom · O/J/H");
        ui.text(Draw.ellipsize(font, keys, width - 12), 6, y - 14, 0xD0FFFFFF);
    }

    /** A button at x if it fits before right; returns the next x. */
    private int place(Ui ui, int x, int y, int right, String label, Ui.Kind kind, Runnable action) {
        int w = ui.buttonWidth(label);
        if (x + w > right) return x;
        ui.button(x, y, w, 16, label, kind, true, action);
        return x + w + 4;
    }

    private String camName() {
        return switch (cam) {
            case FIRST -> t("от первого лица", "first person", "Ego-Sicht");
            case THIRD -> t("сзади", "behind", "von hinten");
            case FREE -> t("свободная", "free", "frei");
            case ORBIT -> t("обзор", "overview", "Übersicht");
        };
    }

    /** Health bars of everyone in view; click a name to follow that player. */
    private void players(Ui ui, int x, int y) {
        for (UUID id : model.playersAt(time)) {
            PoseEvent.Pose p = model.poseAt(id, time);
            if (p == null) continue;
            String name = model.name(id);
            boolean me = id.equals(model.self()), fol = id.equals(follow);
            int w = 120;
            Draw.round(ui.g, x, y, w, 20, 3, fol ? 0xD0303030 : 0xB0000000);
            ui.text(Draw.ellipsize(font, name, w - 40), x + 5, y + 3, me ? 0xFF55FF55 : 0xFFFF7070);
            if (Float.isFinite(p.health())) {
                ui.textRight(Fmt.num(p.health() / 2.0, 1) + "❤", x + w - 5, y + 3, 0xFFFFFFFF);
                int bw = w - 10, hw = (int) Math.round(bw * Mth.clamp(p.health() / 20.0, 0, 1));
                ui.g.fill(x + 5, y + 14, x + 5 + bw, y + 16, 0x60FFFFFF);
                ui.g.fill(x + 5, y + 14, x + 5 + hw, y + 16, p.health() > 10 ? 0xFF55DD55 : p.health() > 5 ? 0xFFFFC040 : 0xFFFF4040);
            }
            ui.click(x, y, w, 20, () -> follow = id);
            y += 23;
        }
    }

    private void timeline(Ui ui, int x, int y, int w) {
        String tl = Fmt.clockMs(time) + " / " + Fmt.clock(model.end());
        int tw = font.width(tl);
        ui.text(tl, x + w - tw, y + 4, 0xFFFFFFFF);
        sx = x;
        sw = Math.max(10, w - tw - 10);
        sy = y + 6;
        var g = ui.g;
        long s = model.start(), len = Math.max(1, model.end() - s);
        g.fill(sx, sy, sx + sw, sy + 4, 0x80FFFFFF);
        for (AttackEvent a : model.attacks()) {
            if (a.outcome() != Outcome.HIT_CONFIRMED || a.t() < s || a.t() > model.end()) continue;
            int px = sx + (int) ((a.t() - s) * sw / len);
            g.fill(px, sy - 3, px + 1, sy, 0xFF55FF55);
        }
        for (IncomingHitEvent h : model.incoming()) {
            if (h.t() < s || h.t() > model.end()) continue;
            int px = sx + (int) ((h.t() - s) * sw / len);
            g.fill(px, sy - 3, px + 1, sy, 0xFFFF5555);
        }
        for (ActionEvent a : model.actions()) {
            if (a.t() < s || a.t() > model.end()) continue;
            int px = sx + (int) ((a.t() - s) * sw / len);
            g.fill(px, sy + 4, px + 1, sy + 8, ReplayView.actionColor(a));
        }
        for (ModeStats.Round r : model.rounds()) {
            if (r.to() < s || r.to() > model.end()) continue;
            int px = sx + (int) ((r.to() - s) * sw / len);
            g.fill(px, sy - 5, px + 1, sy + 9, 0xFFFFFFFF);
        }
        int kx = sx + (int) ((time - s) * sw / len);
        g.fill(sx, sy, kx, sy + 4, Theme.ACCENT);
        Draw.circle(g, kx - 4, sy - 2, 9, scrubbing ? 0xFFFFFFFF : Theme.ACCENT);
    }

    /** Events of the last moment with where each value comes from (observed, calculated, estimated). */
    private void moment(Ui ui) {
        List<String> lines = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        List<Event> ev = new ArrayList<>();
        for (AttackEvent a : model.attacks()) if (a.t() <= time && time - a.t() <= MOMENT_MS) ev.add(a);
        for (IncomingHitEvent h : model.incoming()) if (h.t() <= time && time - h.t() <= MOMENT_MS) ev.add(h);
        for (ActionEvent a : model.actions()) if (a.t() <= time && time - a.t() <= MOMENT_MS) ev.add(a);
        ev.sort(Comparator.comparingLong(Event::t).reversed());
        for (Event e : ev) {
            if (lines.size() >= 5) break;
            String text;
            Evidence evd;
            switch (e) {
                case AttackEvent a -> {
                    boolean hit = a.outcome() == Outcome.HIT_CONFIRMED;
                    text = (hit ? t("ваш удар", "your hit", "dein Treffer") : a.outcome() == Outcome.MISS ? t("промах", "miss", "Fehlschlag")
                            : t("удар без подтв.", "unconfirmed hit", "unbestätigter Treffer"))
                            + (Double.isFinite(a.reach()) ? " · " + Fmt.num(a.reach(), 2) + t(" бл.", " bl.", " Bl.") : "")
                            + (a.type() == HitType.CRIT ? " · crit" : "");
                    evd = hit || a.outcome() == Outcome.MISS ? Evidence.CALCULATED : Evidence.ESTIMATED;
                }
                case IncomingHitEvent h -> {
                    text = t("удар по вам", "hit on you", "Treffer auf dich")
                            + (Double.isFinite(h.reach()) ? " · " + Fmt.num(h.reach(), 2) + t(" бл.", " bl.", " Bl.") : "");
                    evd = Double.isFinite(h.reach()) ? Evidence.CALCULATED : Evidence.OBSERVED;
                }
                case ActionEvent a -> {
                    text = (a.self() ? t("вы: ", "you: ", "du: ") : (a.whoName() == null ? "?" : a.whoName()) + ": ") + a.action().label();
                    evd = a.evidenceOr();
                }
                default -> {
                    continue;
                }
            }
            lines.add(text + " · " + evd.label());
            colors.add(StatsView.evidenceColor(evd));
        }
        if (lines.isEmpty()) return;
        int pw = 0;
        for (String l : lines) pw = Math.max(pw, font.width(l));
        pw = Math.min(pw + 10, width / 2);
        int ph = lines.size() * 11 + 6, px = width - pw - 4, py = 4;
        Draw.round(ui.g, px, py, pw, ph, 3, 0xC0000000);
        for (int k = 0; k < lines.size(); k++) ui.text(Draw.ellipsize(font, lines.get(k), pw - 10), px + 5, py + 4 + k * 11, colors.get(k));
    }

    // ---------------------------------------------------------------- input

    private void togglePlay() {
        if (!playing && time >= model.end()) time = model.start();
        playing = !playing;
    }

    private void seek(long t) {
        time = Math.max(model.start(), Math.min(model.end(), t));
    }

    private void step(int dir) {
        playing = false;
        seek(time + dir * TICK_MS);
    }

    private void round(int dir) {
        List<ModeStats.Round> rs = model.rounds();
        long target = dir > 0 ? model.end() : model.start();
        if (dir > 0) {
            for (ModeStats.Round r : rs) if (r.to() > time + 100) { target = r.to(); break; }
        } else {
            for (int i = rs.size() - 1; i >= 0; i--) if (rs.get(i).to() < time - 1000) { target = rs.get(i).to(); break; }
        }
        seek(target);
    }

    private void nextCam() {
        Cam[] all = Cam.values();
        Cam next = all[(cam.ordinal() + 1) % all.length];
        if (next == Cam.FREE) {
            // Start the free camera where the current one is, so it does not jump.
            double[] p = new double[3];
            float[] r = new float[2];
            camera(p, r);
            freeX = p[0];
            freeY = p[1];
            freeZ = p[2];
            freeYaw = r[0];
            freePitch = r[1];
        }
        cam = next;
    }

    private void nextPlayer() {
        List<UUID> ps = model.playersAt(time);
        if (ps.isEmpty()) ps = model.players();
        if (ps.isEmpty()) return;
        int i = ps.indexOf(follow);
        follow = ps.get((i + 1) % ps.size());
        if (cam == Cam.FREE || cam == Cam.ORBIT) cam = Cam.THIRD;
    }

    /** Development screenshots: 1 first person, 2 overview, 3 free, 4 behind again with hidden HUD. */
    public void devCamera(int shot) {
        switch (shot) {
            case 1 -> cam = Cam.FIRST;
            case 2 -> cam = Cam.ORBIT;
            case 3 -> nextCam();
            default -> {
                cam = Cam.THIRD;
                hud = false;
            }
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int k = event.key();
        switch (k) {
            case GLFW.GLFW_KEY_SPACE -> togglePlay();
            case GLFW.GLFW_KEY_LEFT -> seek(time - SKIP_MS);
            case GLFW.GLFW_KEY_RIGHT -> seek(time + SKIP_MS);
            case GLFW.GLFW_KEY_COMMA -> step(-1);
            case GLFW.GLFW_KEY_PERIOD -> step(1);
            case GLFW.GLFW_KEY_LEFT_BRACKET -> speed = Math.max(0, speed - 1);
            case GLFW.GLFW_KEY_RIGHT_BRACKET -> speed = Math.min(SPEED.length - 1, speed + 1);
            case GLFW.GLFW_KEY_N -> round(-1);
            case GLFW.GLFW_KEY_M -> round(1);
            case GLFW.GLFW_KEY_C -> nextCam();
            case GLFW.GLFW_KEY_V -> nextPlayer();
            case GLFW.GLFW_KEY_O -> hitboxes = !hitboxes;
            case GLFW.GLFW_KEY_J -> aimRays = !aimRays;
            case GLFW.GLFW_KEY_H, GLFW.GLFW_KEY_F1 -> hud = !hud;
            default -> {
                return super.keyPressed(event);
            }
        }
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0 && hud) {
            for (int i = targets.size() - 1; i >= 0; i--) {
                Ui.Target tg = targets.get(i);
                if (tg.contains(event.x(), event.y())) {
                    tg.action().run();
                    return true;
                }
            }
            if (event.x() >= sx - 2 && event.x() <= sx + sw + 2 && event.y() >= sy - 6 && event.y() <= sy + 10) {
                scrubbing = true;
                scrub(event.x());
                return true;
            }
        }
        dragging = true;
        lastMx = event.x();
        lastMy = event.y();
        return true;
    }

    private void scrub(double mx) {
        double k = Math.max(0, Math.min(1, (mx - sx) / Math.max(1, sw)));
        seek(model.start() + Math.round(k * (model.end() - model.start())));
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (scrubbing) {
            scrub(event.x());
            return true;
        }
        if (!dragging) return false;
        float sens = sensitivity;
        float ddx = (float) (event.x() - lastMx) * sens, ddy = (float) (event.y() - lastMy) * sens;
        lastMx = event.x();
        lastMy = event.y();
        switch (cam) {
            case FREE -> {
                freeYaw += ddx;
                freePitch = Mth.clamp(freePitch + ddy, -90, 90);
            }
            case ORBIT -> {
                orbitYaw += ddx;
                orbitPitch = Mth.clamp(orbitPitch + ddy, -10, 89);
            }
            case THIRD -> {
                thirdYaw += ddx;
                thirdPitch = Mth.clamp(thirdPitch + ddy, -80, 85);
            }
            case FIRST -> {
            }
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        scrubbing = false;
        dragging = false;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        double f = scrollY > 0 ? 0.85 : 1.18;
        switch (cam) {
            case ORBIT -> orbitDist = Mth.clamp(orbitDist * f, 2, 60);
            case THIRD -> thirdDist = Mth.clamp(thirdDist * f, 1.5, 20);
            case FIRST, FREE -> fov = (float) Mth.clamp(fov * f, 20, 110);
        }
        return true;
    }
}
