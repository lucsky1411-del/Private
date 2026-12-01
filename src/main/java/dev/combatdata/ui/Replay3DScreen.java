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
import java.util.EnumSet;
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
    private boolean playing, scrubbing, dragging, hud = true, overlayMenu;
    private int speed = 3;
    private long lastNs;
    private Cam cam = Cam.THIRD;

    /** Every element of the overlay; each can be switched off in the overlay menu (U), remembered in the settings. */
    enum Layer {
        ANALYSIS("Панель анализа", "Analysis panel", "Analyse-Panel", "Tab"),
        SUMMARY("Сводка раунда", "Round summary", "Runden-Auswertung", null),
        ZONES("Зоны попаданий", "Hit zones", "Trefferzonen", null),
        EVENTS("Список событий", "Event list", "Ereignisliste", null),
        MOMENT("Текущий момент (без панели)", "This moment (without panel)", "Aktueller Moment (ohne Panel)", null),
        PLAYERS("Игроки и здоровье", "Players and health", "Spieler und Leben", null),
        ITEMS("Предметы в руках", "Held items", "Items in der Hand", null),
        INVENTORY("Инвентарь", "Inventory", "Inventar", "I"),
        COMBO("Счётчик комбо", "Combo counter", "Combo-Zähler", null),
        NAMES("Имена над игроками", "Name tags", "Namensschilder", null),
        HITBOXES("Хитбоксы", "Hitboxes", "Hitboxen", "O"),
        RAYS("Направление взгляда", "Look direction", "Blickrichtung", "J"),
        ATTACK_RAYS("Линии ударов", "Hit lines", "Trefferlinien", null),
        MARKERS("Метки попаданий", "Hit markers", "Treffermarker", null),
        LABELS("Подписи попаданий", "Hit labels", "Treffer-Beschriftung", null),
        SPACING("Линия дистанции", "Spacing line", "Abstandslinie", "G"),
        TRAILS("Следы движения", "Movement trails", "Bewegungsspuren", "T"),
        HELD("Предмет в руке (от 1-го лица)", "Held item (first person)", "Item in der Hand (Ego-Sicht)", null),
        KEYS("Подсказка клавиш", "Key help", "Tastenhilfe", null);

        final String ru, en, de, key;

        Layer(String ru, String en, String de, String key) {
            this.ru = ru;
            this.en = en;
            this.de = de;
            this.key = key;
        }

        String label() {
            return t(ru, en, de);
        }
    }

    private final EnumSet<Layer> off = EnumSet.noneOf(Layer.class);

    private boolean on(Layer l) {
        return !off.contains(l);
    }

    private void toggle(Layer l) {
        if (!off.remove(l)) off.add(l);
        save();
    }

    private void save() {
        var st = dev.combatdata.CombatDataClient.settings();
        st.replayHidden = new ArrayList<>();
        for (Layer l : off) st.replayHidden.add(l.name());
        dev.combatdata.CombatDataClient.saveSettings();
    }
    private UUID follow;
    private double freeX, freeY, freeZ;
    private float freeYaw, freePitch = 20, orbitYaw = 30, orbitPitch = 35, thirdYaw, thirdPitch = 15, fov = 70;
    private double orbitDist = 9, thirdDist = 4;
    private double lastMx, lastMy;
    private float sensitivity = 0.4f;
    private int sx, sw, sy;

    // Analysis: event list with details, trails, spacing, hit markers; camera keyframes like a video editor.
    private final List<ReplayAnalysis.Item> items;
    private final CameraPath path = new CameraPath();
    private boolean pathPlaying;

    private int selected = -1, listScroll;
    private int panelX, panelY, panelW, panelH;
    private List<Replay3DState.Quad> fluidQuads = List.of();
    private double[] lastCam = new double[3];
    private float[] lastRot = new float[2];
    private static final long TRAIL_MS = 1500, MARK_MS = 700;
    /** Width of the 3D view: the analysis panel gets its own column so it never covers the fight. */
    private int viewW;

    private int viewX;

    private int panelWidth() {
        return (int) Math.max(140, Math.min(width * 0.5, Math.max(170, Math.min(240, (int) (width / 3.5))) * panelScale));
    }

    public Replay3DScreen(Screen parent, Recording rec, long startT) {
        super(Component.literal("Combat Data 3D"));
        this.parent = parent;
        this.model = new Replay3D(rec);
        follow = model.self();
        items = ReplayAnalysis.items(model);
        loadLayout();
        for (String n : dev.combatdata.CombatDataClient.settings().replayHidden) {
            try {
                off.add(Layer.valueOf(n));
            } catch (IllegalArgumentException ignored) {
            }
        }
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
        CameraPath.Key pk = pathPlaying && path.usable() ? path.at(time) : null;
        if (pathPlaying && playing && time >= path.end()) playing = false;
        if (pk != null) {
            camPos[0] = pk.x();
            camPos[1] = pk.y();
            camPos[2] = pk.z();
            camRot[0] = pk.yaw();
            camRot[1] = pk.pitch();
        } else camera(camPos, camRot);
        lastCam = camPos;
        lastRot = camRot;
        List<AvatarRenderState> avatars = new ArrayList<>();
        List<Replay3DState.Line> lines = new ArrayList<>();
        for (UUID id : model.playersAt(time)) {
            PoseEvent.Pose p = model.poseAt(id, time);
            if (p == null) continue;
            boolean hidden = cam == Cam.FIRST && id.equals(follow);
            if (!hidden) {
                AvatarRenderState a = avatar(id, p);
                // The followed player's health is in the list on the left; its tag would sit right in front of the camera.
                if ((cam == Cam.THIRD && id.equals(follow)) || cam == Cam.FIRST || !on(Layer.NAMES)) a.nameTag = null;
                avatars.add(a);
            }
            if (on(Layer.HITBOXES) && !hidden) hitbox(lines, p, id.equals(model.self()) ? 0xFF55FF55 : id.equals(follow) ? 0xFFFFD050 : 0xFFFF5555);
            if (on(Layer.RAYS) && !hidden) look(lines, p);
        }
        if (on(Layer.ATTACK_RAYS)) attackRays(lines);
        if (on(Layer.TRAILS)) trails(lines);
        UUID other = follow == null ? null : ReplayAnalysis.nearest(model, follow, time);
        if (on(Layer.SPACING) && other != null) spacingLine(lines, follow, other);
        List<Replay3DState.BlockDraw> bd = blocks();
        List<Replay3DState.Quad> quads = new ArrayList<>(fluidQuads);
        if (on(Layer.MARKERS)) hitMarkers(quads);
        boolean panelShown = on(Layer.ANALYSIS) && hud;
        viewW = panelShown ? width - panelWidth() - 8 : width;
        viewX = panelShown && panelLeft ? width - viewW : 0;
        g.guiRenderState.submitPicturesInPictureState(new Replay3DState(viewX, 0, viewX + viewW, height, null,
                new Replay3DState.Scene(camPos[0], camPos[1], camPos[2], camRot[0], camRot[1], fov, avatars, bd, lines, quads)));
        labels(ui, other);
        if (cam == Cam.FIRST && pk == null && on(Layer.HELD)) heldItem(ui);
        if (hud) hud(ui);
        else ui.text(t("H — показать интерфейс", "H — show interface", "H — Oberfläche zeigen"), 6, 6, 0xC0FFFFFF);
        if (overlayMenu) overlayMenu(ui);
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
        fluidQuads = fluids(states);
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
        Draw.round(g, viewX + 4, 4, tw, 14, 3, 0xB0000000);
        ui.text(title, viewX + 9, 7, 0xFFFFFFFF);
        if (on(Layer.ANALYSIS)) panel(ui);
        if (on(Layer.PLAYERS)) widget(ui, Widget.PLAYERS, this::players);
        if (on(Layer.INVENTORY)) widget(ui, Widget.INVENTORY, this::inventoryPanel);
        if (on(Layer.COMBO)) widget(ui, Widget.COMBO, this::combo);
        if (!on(Layer.ANALYSIS) && on(Layer.MOMENT)) widget(ui, Widget.MOMENT, this::moment);
        if (editMode) editToolbar(ui);
        if (pathPlaying) {
            String n = t("Камерный путь", "Camera path", "Kamerafahrt") + " · " + path.keys().size() + t(" ключей", " keys", " Keys");
            ui.textCenter(n, viewX + viewW / 2, 22, 0xFFFFD050);
        }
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
        x = place(ui, x, y, right, "Overlay ⚙", overlayMenu ? Ui.Kind.PRIMARY : Ui.Kind.SECONDARY, () -> overlayMenu = !overlayMenu);
        x = place(ui, x, y, right, t("Анализ", "Analysis", "Analyse") + (on(Layer.ANALYSIS) ? " ✔" : ""), on(Layer.ANALYSIS) ? Ui.Kind.PRIMARY : Ui.Kind.SECONDARY,
                () -> toggle(Layer.ANALYSIS));
        x = place(ui, x, y, right, t("Инвентарь", "Inventory", "Inventar") + (on(Layer.INVENTORY) ? " ✔" : ""), on(Layer.INVENTORY) ? Ui.Kind.PRIMARY : Ui.Kind.SECONDARY,
                () -> toggle(Layer.INVENTORY));
        x = place(ui, x, y, right, "+ Key", Ui.Kind.GHOST, this::addKey);
        if (path.usable()) x = place(ui, x, y, right, pathPlaying ? t("Путь ■", "Path ■", "Fahrt ■") : t("Путь ▶", "Path ▶", "Fahrt ▶"),
                Ui.Kind.SECONDARY, this::togglePath);
        String hb = t("Хитбоксы", "Hitboxes", "Hitboxen"), ar = t("Лучи", "Rays", "Strahlen");
        if (x + font.width(hb) + font.width(ar) + 28 <= right) {
            ui.chip(x, y + 2, font.width(hb) + 12, hb, on(Layer.HITBOXES), () -> toggle(Layer.HITBOXES));
            x += font.width(hb) + 16;
            ui.chip(x, y + 2, font.width(ar) + 12, ar, on(Layer.RAYS), () -> toggle(Layer.RAYS));
        }
        timeline(ui, 6, height - BAR_H + 2, width - 12);
        String keys = t("пробел ▶ · ←/→ 5 с · ,/. тик · [ ] скорость · N/M раунд · C камера · V игрок · U оверлей · L расстановка · Tab анализ · I инвентарь · ↑/↓ события · T следы · G дистанция · K ключ, P путь · O/J/H",
                "space ▶ · ←/→ 5 s · ,/. tick · [ ] speed · N/M round · C camera · V player · U overlay · L arrange · Tab analysis · I inventory · ↑/↓ events · T trails · G spacing · K key, P path · O/J/H",
                "Leertaste ▶ · ←/→ 5 s · ,/. Tick · [ ] Tempo · N/M Runde · C Kamera · V Spieler · U Overlay · L Anordnen · Tab Analyse · I Inventar · ↑/↓ Ereignisse · T Spuren · G Abstand · K Key, P Fahrt · O/J/H");
        if (on(Layer.KEYS)) ui.text(Draw.ellipsize(font, keys, width - 12), 6, y - 14, 0xD0FFFFFF);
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
    private int[] players(Ui ui) {
        int x = 0, y = 0, rowsDrawn = 0;
        for (UUID id : model.playersAt(time)) {
            PoseEvent.Pose p = model.poseAt(id, time);
            if (p == null) continue;
            String name = model.name(id);
            boolean me = id.equals(model.self()), fol = id.equals(follow);
            int w = 160;
            Draw.round(ui.g, x, y, w, 20, 3, fol ? 0xD0303030 : 0xB0000000);
            List<String> eq = model.equipAt(id, time);
            ItemStack main = item(eq, EquipEvent.MAIN), off = item(eq, EquipEvent.OFF);
            ui.g.pose().pushMatrix();
            ui.g.pose().translate(x + w + 2, y + 2);
            ui.g.pose().scale(1f);
            if (on(Layer.ITEMS) && !main.isEmpty()) ui.g.renderItem(main, 0, 0);
            if (on(Layer.ITEMS) && !off.isEmpty()) ui.g.renderItem(off, 17, 0);
            ui.g.pose().popMatrix();
            ui.text(Draw.ellipsize(font, name, w - 40), x + 5, y + 3, me ? 0xFF55FF55 : 0xFFFF7070);
            if (Float.isFinite(p.health())) {
                ui.textRight(Fmt.num(p.health() / 2.0, 1) + "❤", x + w - 5, y + 3, 0xFFFFFFFF);
                int bw = w - 10, hw = (int) Math.round(bw * Mth.clamp(p.health() / 20.0, 0, 1));
                ui.g.fill(x + 5, y + 14, x + 5 + bw, y + 16, 0x60FFFFFF);
                ui.g.fill(x + 5, y + 14, x + 5 + hw, y + 16, p.health() > 10 ? 0xFF55DD55 : p.health() > 5 ? 0xFFFFC040 : 0xFFFF4040);
            }
            ui.click(x, y, w, 20, () -> follow = id);
            if (ui.hover(x, y, w, 20)) ui.tooltip(t("Клик: следить за игроком", "Click: follow this player", "Klick: diesem Spieler folgen"));
            y += 23;
            rowsDrawn++;
        }
        if (rowsDrawn == 0 && editMode) {
            Draw.round(ui.g, 0, 0, 160, 20, 3, 0x80000000);
            ui.text(t("Игроки", "Players", "Spieler"), 5, 6, 0xFF909090);
            rowsDrawn = 1;
        }
        return new int[]{160 + 36, Math.max(20, rowsDrawn * 23 - 3)};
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
        for (CameraPath.Key k : path.keys()) {
            if (k.t() < s || k.t() > model.end()) continue;
            int px = sx + (int) ((k.t() - s) * sw / len);
            g.fill(px - 2, sy - 6, px + 3, sy - 3, 0xFFFFD050);
        }
        long[] rb = ReplayAnalysis.roundBounds(model, time);
        int r0 = sx + (int) ((rb[0] - s) * sw / len), r1 = sx + (int) ((rb[1] - s) * sw / len);
        g.fill(r0, sy + 9, Math.max(r0 + 1, r1), sy + 10, 0x90FFFFFF);
        int kx = sx + (int) ((time - s) * sw / len);
        g.fill(sx, sy, kx, sy + 4, Theme.ACCENT);
        Draw.circle(g, kx - 4, sy - 2, 9, scrubbing ? 0xFFFFFFFF : Theme.ACCENT);
    }

    /** Events of the last moment with where each value comes from (observed, calculated, estimated). */
    private int[] moment(Ui ui) {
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
        if (lines.isEmpty()) {
            if (!editMode) return new int[]{200, 17};
            lines.add(t("Текущий момент", "This moment", "Aktueller Moment"));
            colors.add(0xFF909090);
        }
        int pw = 200;
        for (String l : lines) pw = Math.max(pw, font.width(l) + 10);
        pw = Math.min(pw, 320);
        int ph = lines.size() * 11 + 6;
        Draw.round(ui.g, 0, 0, pw, ph, 3, 0xC0000000);
        for (int k = 0; k < lines.size(); k++) ui.text(Draw.ellipsize(font, lines.get(k), pw - 10), 5, 4 + k * 11, colors.get(k));
        return new int[]{pw, ph};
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

    // ---------------------------------------------------------------- layout

    /** Overlay parts that can be moved and resized in the arrange mode (L). */
    enum Widget {
        PLAYERS("Игроки", "Players", "Spieler"), INVENTORY("Инвентарь", "Inventory", "Inventar"),
        COMBO("Комбо", "Combo", "Combo"), MOMENT("Текущий момент", "This moment", "Aktueller Moment");

        final String ru, en, de;

        Widget(String ru, String en, String de) {
            this.ru = ru;
            this.en = en;
            this.de = de;
        }
    }

    /** Top-left corner as a fraction of the screen, so a layout fits any window size, and a scale. */
    record Place(float fx, float fy, float scale) {
    }

    private final EnumMap<Widget, Place> places = new EnumMap<>(Widget.class);
    private final EnumMap<Widget, int[]> sizes = new EnumMap<>(Widget.class);
    /** Screen rectangle of each widget drawn this frame: x, y, w, h. */
    private final EnumMap<Widget, int[]> rects = new EnumMap<>(Widget.class);
    private boolean editMode, panelLeft, resizing;
    private float panelScale = 1;
    private Widget dragWidget;
    private double grabX, grabY;

    private Place place(Widget w) {
        Place p = places.get(w);
        if (p != null) return p;
        int[] sz = sizes.getOrDefault(w, new int[]{100, 20});
        // Defaults: players under the title, inventory bottom left sized to fit, combo in the middle, moment top right.
        Place d = switch (w) {
            case PLAYERS -> new Place((viewX + 4f) / width, 22f / height, 1f);
            case INVENTORY -> {
                float sc = (float) Math.min(1.0, Math.min(viewW * 0.40 / sz[0], (height - BAR_H - 40) * 0.45 / sz[1]));
                yield new Place((viewX + 4f) / width, (height - BAR_H - 34 - sz[1] * sc) / height, sc);
            }
            case COMBO -> new Place((viewX + viewW / 2f - sz[0] * 0.75f) / width, 0.62f, 1.5f);
            case MOMENT -> new Place((viewX + viewW - sz[0] - 4f) / width, 4f / height, 1f);
        };
        return d;
    }

    /** Draws a widget at its place and scale; its clicks and tooltip are mapped back to the screen. */
    private void widget(Ui ui, Widget w, java.util.function.Function<Ui, int[]> draw) {
        Place p = place(w);
        int[] sz = sizes.getOrDefault(w, new int[]{100, 20});
        float sc = p.scale();
        int ox = (int) Mth.clamp(Math.round(p.fx() * width), 0, Math.max(0, width - sz[0] * sc));
        int oy = (int) Mth.clamp(Math.round(p.fy() * height), 0, Math.max(0, height - sz[1] * sc));
        var g = ui.g;
        g.pose().pushMatrix();
        g.pose().translate(ox, oy);
        g.pose().scale(sc);
        int start = targets.size();
        Ui local = new Ui(g, font, (int) Math.floor((ui.mx - ox) / sc), (int) Math.floor((ui.my - oy) / sc), targets, 0);
        int[] got = draw.apply(local);
        g.pose().popMatrix();
        sizes.put(w, got);
        // Click areas back into screen coordinates (none in arrange mode: there a click grabs the widget).
        List<Ui.Target> added = new ArrayList<>(targets.subList(start, targets.size()));
        targets.subList(start, targets.size()).clear();
        if (!editMode) {
            for (Ui.Target tg : added) {
                targets.add(new Ui.Target(ox + Math.round(tg.x() * sc), oy + Math.round(tg.y() * sc), Math.round(tg.w() * sc),
                        Math.round(tg.h() * sc), tg.layer(), tg.action()));
            }
            if (local.pendingTip() != null) ui.tooltip(local.pendingTip());
        }
        int rw = Math.round(got[0] * sc), rh = Math.round(got[1] * sc);
        rects.put(w, new int[]{ox, oy, rw, rh});
        if (editMode) {
            boolean hov = ui.hover(ox, oy, rw, rh) || dragWidget == w;
            int c = hov ? 0xFFFFD050 : 0xC0FFFFFF;
            g.fill(ox - 1, oy - 1, ox + rw + 1, oy, c);
            g.fill(ox - 1, oy + rh, ox + rw + 1, oy + rh + 1, c);
            g.fill(ox - 1, oy, ox, oy + rh, c);
            g.fill(ox + rw, oy, ox + rw + 1, oy + rh, c);
            g.fill(ox + rw - 5, oy + rh - 5, ox + rw + 2, oy + rh + 2, c);
            String name = t(w.ru, w.en, w.de) + " · " + Math.round(sc * 100) + "%";
            Draw.round(g, ox, Math.max(0, oy - 11), font.width(name) + 6, 10, 2, 0xD0000000);
            ui.text(name, ox + 3, Math.max(1, oy - 10), c);
        }
    }

    private boolean grabWidget(double mx, double my) {
        for (Widget w : Widget.values()) {
            int[] r = rects.get(w);
            if (r == null) continue;
            boolean corner = mx >= r[0] + r[2] - 6 && mx <= r[0] + r[2] + 3 && my >= r[1] + r[3] - 6 && my <= r[1] + r[3] + 3;
            if (!corner && (mx < r[0] || mx >= r[0] + r[2] || my < r[1] || my >= r[1] + r[3])) continue;
            dragWidget = w;
            resizing = corner;
            grabX = mx - r[0];
            grabY = my - r[1];
            return true;
        }
        return false;
    }

    private void dragTo(double mx, double my) {
        Widget w = dragWidget;
        Place p = place(w);
        int[] sz = sizes.getOrDefault(w, new int[]{100, 20});
        if (resizing) {
            int[] r = rects.get(w);
            double sc = Math.max((mx - r[0]) / Math.max(1, sz[0]), (my - r[1]) / Math.max(1, sz[1]));
            places.put(w, new Place(p.fx(), p.fy(), (float) Mth.clamp(sc, 0.4, 3)));
        } else {
            places.put(w, new Place((float) Mth.clamp((mx - grabX) / width, 0, 1), (float) Mth.clamp((my - grabY) / height, 0, 1), p.scale()));
        }
    }

    /** Arrange-mode toolbar: panel side and width, reset, done. */
    private void editToolbar(Ui ui) {
        var g = ui.g;
        String side = t("Панель: ", "Panel: ", "Panel: ") + (panelLeft ? t("слева", "left", "links") : t("справа", "right", "rechts"));
        String narrow = t("Панель −", "Panel −", "Panel −"), wide = t("Панель +", "Panel +", "Panel +");
        String reset = t("Сбросить", "Reset", "Zurücksetzen"), done = t("Готово", "Done", "Fertig");
        String hint = t("Тяни, чтобы двигать · угол или колесо: размер", "Drag to move · corner or wheel: size", "Ziehen: verschieben · Ecke oder Mausrad: Größe");
        int w = ui.buttonWidth(side) + ui.buttonWidth(narrow) + ui.buttonWidth(wide) + ui.buttonWidth(reset) + ui.buttonWidth(done) + 4 * 4 + 12;
        w = Math.max(w, font.width(hint) + 12);
        int x0 = (width - w) / 2, y0 = height - BAR_H - 18 - 50;
        g.nextStratum();
        Draw.round(g, x0, y0, w, 40, 4, 0xF0181C22);
        ui.textCenter(hint, width / 2, y0 + 5, 0xFFFFD050);
        int x = x0 + 6, y = y0 + 18;
        ui.button(x, y, ui.buttonWidth(side), 16, side, Ui.Kind.SECONDARY, true, () -> { panelLeft = !panelLeft; saveLayout(); });
        x += ui.buttonWidth(side) + 4;
        ui.button(x, y, ui.buttonWidth(narrow), 16, narrow, Ui.Kind.GHOST, true, () -> { panelScale = Math.max(0.6f, panelScale - 0.1f); saveLayout(); });
        x += ui.buttonWidth(narrow) + 4;
        ui.button(x, y, ui.buttonWidth(wide), 16, wide, Ui.Kind.GHOST, true, () -> { panelScale = Math.min(1.8f, panelScale + 0.1f); saveLayout(); });
        x += ui.buttonWidth(wide) + 4;
        ui.button(x, y, ui.buttonWidth(reset), 16, reset, Ui.Kind.GHOST, true, () -> {
            places.clear();
            panelLeft = false;
            panelScale = 1;
            saveLayout();
        });
        x += ui.buttonWidth(reset) + 4;
        ui.button(x, y, ui.buttonWidth(done), 16, done, Ui.Kind.PRIMARY, true, () -> { editMode = false; saveLayout(); });
    }

    private void saveLayout() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<Widget, Place> e : places.entrySet()) {
            Place p = e.getValue();
            out.add(String.format(Locale.ROOT, "%s:%.4f:%.4f:%.3f", e.getKey().name(), p.fx(), p.fy(), p.scale()));
        }
        out.add(String.format(Locale.ROOT, "PANEL:%s:%.3f", panelLeft ? "left" : "right", panelScale));
        dev.combatdata.CombatDataClient.settings().replayLayout = out;
        dev.combatdata.CombatDataClient.saveSettings();
    }

    private void loadLayout() {
        for (String s : dev.combatdata.CombatDataClient.settings().replayLayout) {
            String[] p = s.split(":");
            try {
                if (p[0].equals("PANEL") && p.length >= 3) {
                    panelLeft = p[1].equals("left");
                    panelScale = (float) Mth.clamp(Float.parseFloat(p[2]), 0.6, 1.8);
                } else if (p.length >= 4) {
                    places.put(Widget.valueOf(p[0]), new Place(Float.parseFloat(p[1]), Float.parseFloat(p[2]),
                            (float) Mth.clamp(Float.parseFloat(p[3]), 0.4, 3)));
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- overlay menu

    /** Checklist of every overlay element; changes apply at once and are remembered for the next replay. */
    private void overlayMenu(Ui ui) {
        var g = ui.g;
        Layer[] all = Layer.values();
        int colW = 170, rowH = 13;
        int cols = width >= 2 * colW + 24 ? 2 : 1, rows = (all.length + cols - 1) / cols;
        int w = cols * colW + 16, h = 34 + rows * rowH + 26;
        int x0 = Math.max(4, (width - w) / 2), y0 = Math.max(4, (height - BAR_H - 20 - h) / 2);
        // On top of everything else, text included.
        g.nextStratum();
        g.fill(0, 0, width, height, 0x60000000);
        Draw.round(g, x0, y0, w, h, 5, 0xF0181C22);
        ui.text(Theme.head(t("Оверлей", "Overlay", "Overlay")), x0 + 8, y0 + 7, 0xFFFFFFFF);
        ui.textRight(t("клик: вкл/выкл · сохраняется", "click: on/off · remembered", "Klick: an/aus · wird gespeichert"), x0 + w - 8, y0 + 7, 0xFF909090);
        // Clicks on the backdrop close the menu; the rows are added later so they win.
        ui.click(0, 0, width, height, () -> overlayMenu = false);
        ui.click(x0, y0, w, h, () -> { });
        for (int i = 0; i < all.length; i++) {
            Layer l = all[i];
            int cx = x0 + 8 + (i / rows) * colW, cy = y0 + 24 + (i % rows) * rowH;
            boolean onNow = on(l);
            boolean hov = ui.hover(cx - 2, cy - 2, colW - 4, rowH);
            if (hov) g.fill(cx - 2, cy - 2, cx + colW - 6, cy + rowH - 2, 0x30FFFFFF);
            g.fill(cx, cy, cx + 9, cy + 9, 0xFF8B8B8B);
            g.fill(cx + 1, cy + 1, cx + 8, cy + 8, onNow ? 0xFF55DD55 : 0xFF202020);
            ui.text(Draw.ellipsize(font, l.label(), colW - 40), cx + 14, cy + 1, onNow ? 0xFFFFFFFF : 0xFF808080);
            if (l.key != null) ui.textRight(l.key, cx + colW - 10, cy + 1, 0xFF707070);
            ui.click(cx - 2, cy - 2, colW - 4, rowH, () -> toggle(l));
        }
        int by = y0 + h - 20;
        String allOn = t("Всё вкл.", "All on", "Alles an"), minimal = t("Минимум", "Minimal", "Minimal"), def = t("Стандарт", "Default", "Standard"),
                close = t("Готово", "Done", "Fertig");
        int bx = x0 + 8;
        ui.button(bx, by, ui.buttonWidth(allOn), 16, allOn, Ui.Kind.GHOST, true, () -> { off.clear(); save(); });
        bx += ui.buttonWidth(allOn) + 4;
        ui.button(bx, by, ui.buttonWidth(minimal), 16, minimal, Ui.Kind.GHOST, true, () -> {
            off.clear();
            for (Layer l : Layer.values()) if (l != Layer.PLAYERS && l != Layer.HITBOXES && l != Layer.MARKERS) off.add(l);
            save();
        });
        bx += ui.buttonWidth(minimal) + 4;
        ui.button(bx, by, ui.buttonWidth(def), 16, def, Ui.Kind.GHOST, true, () -> { off.clear(); off.add(Layer.INVENTORY); save(); });
        ui.button(x0 + w - 8 - ui.buttonWidth(close), by, ui.buttonWidth(close), 16, close, Ui.Kind.PRIMARY, true, () -> overlayMenu = false);
        String arrange = t("Расставить… (L)", "Arrange… (L)", "Anordnen… (L)");
        ui.button(x0 + w - 12 - ui.buttonWidth(close) - ui.buttonWidth(arrange), by, ui.buttonWidth(arrange), 16, arrange, Ui.Kind.SECONDARY, true,
                () -> { overlayMenu = false; editMode = true; });
    }

    // ---------------------------------------------------------------- analysis

    private void addKey() {
        path.add(new CameraPath.Key(time, lastCam[0], lastCam[1], lastCam[2], lastRot[0], lastRot[1]));
    }

    /** Plays the camera path from its first key; the free camera continues from where the path ends. */
    private void togglePath() {
        if (!path.usable()) return;
        pathPlaying = !pathPlaying;
        if (pathPlaying) {
            time = path.start();
            playing = true;
        } else {
            CameraPath.Key k = path.at(time);
            freeX = k.x();
            freeY = k.y();
            freeZ = k.z();
            freeYaw = k.yaw();
            freePitch = k.pitch();
            cam = Cam.FREE;
        }
    }

    private void selectRel(int d) {
        if (items.isEmpty()) return;
        int i = selected < 0 ? nearestItem() : Math.max(0, Math.min(items.size() - 1, selected + d));
        select(i);
    }

    private int nearestItem() {
        int best = 0;
        for (int i = 0; i < items.size(); i++) if (items.get(i).t() <= time) best = i;
        return best;
    }

    /** Jumps to an event: half a second before it, paused, so the moment can be watched. */
    private void select(int i) {
        selected = i;
        listScroll = Math.max(0, i - 3);
        playing = false;
        pathPlaying = false;
        seek(items.get(i).t() - 500);
    }

    private static int kindColor(ReplayAnalysis.Kind k) {
        return switch (k) {
            case HIT -> 0xFF55FF55;
            case MISS -> 0xFFFFA040;
            case UNCONFIRMED -> 0xFFAAAAAA;
            case TAKEN -> 0xFFFF5555;
            case ACTION -> 0xFFC8A0FF;
        };
    }

    /** Right panel: round summary, then every event (click to jump), the selected one with its details. */
    private void panel(Ui ui) {
        var g = ui.g;
        panelW = panelWidth();
        panelX = panelLeft ? 4 : width - panelW - 4;
        panelY = 4;
        panelH = height - BAR_H - 18 - 12 - panelY;
        g.fill(panelLeft ? 0 : viewW, 0, panelLeft ? width - viewW : width, height, 0xFF101418);
        Draw.round(g, panelX, panelY, panelW, panelH, 4, 0xFF1C2228);
        int x = panelX + 6, y = panelY + 5, w = panelW - 12;
        ReplayAnalysis.RoundSummary r = ReplayAnalysis.round(model, time);
        if (on(Layer.SUMMARY)) y = summary(ui, x, y, w, r);
        if (on(Layer.ZONES) && r.zoned() > 0) y = zones(ui, x, y + 3, w, r);
        if (!on(Layer.EVENTS)) return;
        if (y > panelY + 6) {
            y += 4;
            g.fill(x, y, x + w, y + 1, 0x50FFFFFF);
            y += 4;
        }
        events(ui, x, y, w);
    }

    private int summary(Ui ui, int x, int y, int w, ReplayAnalysis.RoundSummary r) {
        ui.text(Theme.head(t("Раунд ", "Round ", "Runde ") + r.index() + " / " + r.count()), x, y, 0xFFFFFFFF);
        ui.info(x + w - Ui.INFO, y - 1, t("Сводка текущего раунда. Цвет значения = источник: зелёный наблюдено, синий рассчитано, жёлтый оценка.",
                "Summary of the current round. Value color = source: green observed, blue calculated, yellow estimated.",
                "Zusammenfassung der aktuellen Runde. Farbe = Quelle: grün beobachtet, blau berechnet, gelb geschätzt."));
        y += 12;
        if (r.result() != null) {
            ui.text(Draw.ellipsize(font, r.result(), w), x, y, r.result().startsWith(t("победа", "won", "gewonnen")) ? 0xFF55FF55 : 0xFFFF7070);
            y += 11;
        }
        y = kv(ui, x, y, w, t("Попадания / удары", "Hits / swings", "Treffer / Schläge"), r.hits() + " / " + r.attacks()
                + (r.attacks() > 0 ? "  (" + Math.round(r.accuracyPct()) + "%)" : ""), 0xFF55FF55);
        y = kv(ui, x, y, w, t("Получено ударов", "Hits taken", "Treffer kassiert"), String.valueOf(r.taken()), 0xFF55FF55);
        y = kv(ui, x, y, w, t("Лучшее комбо / криты", "Best combo / crits", "Beste Combo / Krits"), r.maxCombo() + " / " + r.crits(), 0xFF55FF55);
        y = kv(ui, x, y, w, t("Средняя дистанция", "Mean reach", "Ø Reichweite"), Double.isNaN(r.reachMean()) ? "—" : Fmt.num(r.reachMean(), 2), 0xFF6FA8FF);
        if (r.totemsYou() + r.totemsThem() + r.pearlsYou() + r.pearlsThem() + r.potsYou() + r.potsThem() > 0) {
            y = kv(ui, x, y, w, t("Тотемы / жемчуг / зелья (вы|они)", "Totems / pearls / pots (you|them)", "Totems / Perlen / Tränke (du|Gegner)"),
                    r.totemsYou() + "|" + r.totemsThem() + "  " + r.pearlsYou() + "|" + r.pearlsThem() + "  " + r.potsYou() + "|" + r.potsThem(), 0xFF55FF55);
        }
        return y;
    }

    private void events(Ui ui, int x, int y, int w) {
        var g = ui.g;
        ui.text(Theme.head(t("События", "Events", "Ereignisse")), x, y, 0xFFFFFFFF);
        ui.textRight(t("↑/↓ · клик", "↑/↓ · click", "↑/↓ · Klick"), x + w, y, 0xFF909090);
        y += 12;
        int bottom = panelY + panelH - 4;
        // Keep the current moment in view while playing.
        int cur = nearestItem();
        int rows = Math.max(1, (bottom - y) / 11 - (selected >= 0 ? items.get(selected).details().size() : 0));
        if (playing) listScroll = Math.max(0, cur - rows / 2);
        listScroll = Math.max(0, Math.min(listScroll, Math.max(0, items.size() - rows)));
        for (int i = listScroll; i < items.size() && y + 10 <= bottom; i++) {
            ReplayAnalysis.Item it = items.get(i);
            boolean sel = i == selected, past = it.t() <= time;
            if (sel) g.fill(x - 2, y - 1, x + w + 2, y + 10, 0x50FFFFFF);
            else if (i == cur) g.fill(x - 2, y - 1, x + w + 2, y + 10, 0x25FFFFFF);
            String tm = shortTime(it.t());
            ui.text(tm, x, y, past ? 0xFFB0B0B0 : 0xFF707070);
            int tx = x + font.width("00:00.0") + 4;
            ui.text(Draw.ellipsize(font, it.text(), x + w - tx - 8), tx, y, kindColor(it.kind()));
            Draw.circle(g, x + w - 5, y + 1, 5, StatsView.evidenceColor(it.evidence()));
            final int idx = i;
            ui.click(x - 2, y - 1, w + 4, 11, () -> select(idx));
            y += 11;
            if (sel) {
                for (String d : it.details()) {
                    if (y + 10 > bottom) break;
                    ui.text(Draw.ellipsize(font, d, w - 10), x + 8, y, 0xFFDDDDDD);
                    y += 11;
                }
            }
        }
    }

    private ItemStack stack(String slot) {
        if (slot == null) return ItemStack.EMPTY;
        return itemCache.computeIfAbsent("inv:" + slot, k -> {
            InventoryEvent.Stack st = InventoryEvent.parse(slot);
            if (st == null) return ItemStack.EMPTY;
            Identifier rid = Identifier.tryParse(st.id());
            Item it = rid == null ? null : BuiltInRegistries.ITEM.getValue(rid);
            if (it == null) return ItemStack.EMPTY;
            ItemStack s = new ItemStack(it, Math.max(1, st.count()));
            if (st.foil()) s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            if (st.damagePct() > 0 && s.getMaxDamage() > 0) s.setDamageValue(s.getMaxDamage() * st.damagePct() / 100);
            return s;
        });
    }

    /** Key items that change in a fight: count now and the change since the round started. */
    private static final String[][] KEY_ITEMS = {{"totem_of_undying", "Totem"}, {"splash_potion", "Pot"}, {"ender_pearl", "Pearl"},
            {"golden_apple", "Gap"}, {"end_crystal", "Crystal"}, {"obsidian", "Obsi"}, {"wind_charge", "Wind"}, {"arrow", "Arrow"}};

    /**
     * Our inventory at this moment like the game shows it (hotbar with the slot in hand, main inventory, armor,
     * offhand, counts and durability), plus what was used this round. Observed: it is our own client's inventory.
     */
    private int[] inventoryPanel(Ui ui) {
        var g = ui.g;
        int cell = 18, pw = 9 * cell + 8 + cell + 6, ph = 4 * cell + 4 + 8 + 14 + 22;
        int px = 0, py = 0;
        Draw.round(g, px, py, pw, ph, 4, 0xE0101418);
        boolean mine = follow == null || follow.equals(model.self());
        InventoryEvent inv = model.inventoryAt(time);
        String title = t("Инвентарь", "Inventory", "Inventar") + (mine ? "" : " · " + model.name(model.self()));
        ui.text(title, px + 5, py + 4, 0xFFFFFFFF);
        ui.textRight(Evidence.OBSERVED.label(), px + pw - 5, py + 4, StatsView.evidenceColor(Evidence.OBSERVED));
        if (inv == null) {
            ui.text(Draw.ellipsize(font, t("Не записан (старая запись)", "Not recorded (older recording)", "Nicht aufgenommen (ältere Aufnahme)"), pw - 10), px + 5, py + 20, 0xFF909090);
            return new int[]{pw, ph};
        }
        int gx = px + 4, gy = py + 16;
        // Main inventory rows 9-35, then the hotbar below with a gap, like the game.
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) slot(ui, gx + col * cell, gy + row * cell, inv.slot(9 + row * 9 + col), false);
        }
        int hy = gy + 3 * cell + 4;
        for (int col = 0; col < 9; col++) slot(ui, gx + col * cell, hy, inv.slot(col), col == inv.selected());
        int ax = gx + 9 * cell + 6;
        int[] armor = {InventoryEvent.HEAD, InventoryEvent.CHEST, InventoryEvent.LEGS, InventoryEvent.FEET};
        for (int i = 0; i < 4; i++) slot(ui, ax, gy + i * cell, inv.slot(armor[i]), false);
        slot(ui, ax, hy, inv.slot(InventoryEvent.OFFHAND), false);
        // Used this round.
        InventoryEvent start = model.inventoryAt(ReplayAnalysis.roundBounds(model, time)[0]);
        StringBuilder sb = new StringBuilder();
        for (String[] k : KEY_ITEMS) {
            int now = inv.count(k[0]), before = start == null ? now : start.count(k[0]);
            if (now == 0 && before == 0) continue;
            if (sb.length() > 0) sb.append("  ");
            sb.append(k[1]).append(' ').append(now);
            if (now != before) sb.append(" (").append(now > before ? "+" : "").append(now - before).append(')');
        }
        String used = sb.length() == 0 ? t("Без изменений в этом раунде", "No change this round", "Keine Änderung in dieser Runde") : sb.toString();
        ui.text(Draw.ellipsize(font, used, pw - 10), px + 5, hy + cell + 4, 0xFFDDDDDD);
        if (!mine) {
            ui.text(Draw.ellipsize(font, t("Инвентарь противника не виден: только рука и броня", "Opponent's inventory is not visible: only hands and armor",
                    "Gegner-Inventar nicht sichtbar: nur Hände und Rüstung"), pw - 10), px + 5, hy + cell + 15, 0xFFFFC040);
        }
        return new int[]{pw, ph};
    }

    private void slot(Ui ui, int x, int y, String s, boolean selectedSlot) {
        var g = ui.g;
        g.fill(x, y, x + 17, y + 17, selectedSlot ? 0xFFFFFFFF : 0xFF8B8B8B);
        g.fill(x + 1, y + 1, x + 16, y + 16, 0xFF373737);
        ItemStack st = stack(s);
        if (st.isEmpty()) return;
        g.renderItem(st, x + 1, y + 1);
        g.renderItemDecorations(font, st, x + 1, y + 1);
        if (ui.hover(x, y, 17, 17)) ui.tooltip(st.getHoverName().getString() + (st.getCount() > 1 ? " ×" + st.getCount() : "")
                + (st.isDamaged() ? "  " + Math.round(100.0 * (st.getMaxDamage() - st.getDamageValue()) / st.getMaxDamage()) + "%" : ""));
    }

    /** First person: the followed player's held item at the bottom right, bobbing with the swing. */
    private void heldItem(Ui ui) {
        PoseEvent.Pose p = follow == null ? null : model.poseAt(follow, time);
        if (p == null) return;
        ItemStack main = item(model.equipAt(follow, time), EquipEvent.MAIN);
        if (main.isEmpty()) return;
        float swing = (float) Math.sin(Math.min(1, p.swing()) * Math.PI);
        float scale = Math.max(3f, height / 70f);
        ui.g.pose().pushMatrix();
        ui.g.pose().translate(viewX + viewW * 0.72f - swing * 30, height - BAR_H - 30 - 16 * scale + swing * 20);
        ui.g.pose().scale(scale);
        ui.g.renderItem(main, 0, 0);
        ui.g.pose().popMatrix();
    }

    private static String shortTime(long ms) {
        long s = ms / 1000;
        return String.format(java.util.Locale.ROOT, "%d:%02d.%d", s / 60, s % 60, (ms % 1000) / 100);
    }

    /**
     * Where your hits landed this round: a hitbox figure (head, body, legs shaded by share) with every hit as a dot
     * as you saw it, and the shares next to it. Calculated from the hit point on the hitbox.
     */
    private int zones(Ui ui, int x, int y, int w, ReplayAnalysis.RoundSummary r) {
        var g = ui.g;
        int fh = 54, fw = 22, fx = x + 4, fy = y;
        int headH = (int) Math.round(fh * (1 - BodyZone.BODY_TOP)), legsH = (int) Math.round(fh * BodyZone.LEGS_TOP);
        int bodyH = fh - headH - legsH;
        int n = Math.max(1, r.zoned());
        int[] counts = {r.head(), r.body(), r.legs()};
        int[] ys = {fy, fy + headH, fy + headH + bodyH}, hs = {headH, bodyH, legsH};
        for (int i = 0; i < 3; i++) {
            int a = 0x30 + (int) (0xA0 * counts[i] / (double) n);
            g.fill(fx, ys[i], fx + fw, ys[i] + hs[i], (a << 24) | 0x55FF55);
            g.fill(fx, ys[i], fx + fw, ys[i] + 1, 0x80FFFFFF);
        }
        g.fill(fx, fy + fh - 1, fx + fw, fy + fh, 0x80FFFFFF);
        g.fill(fx, fy, fx + 1, fy + fh, 0x80FFFFFF);
        g.fill(fx + fw - 1, fy, fx + fw, fy + fh, 0x80FFFFFF);
        for (double[] p : r.hitPoints()) {
            int px = fx + (int) Math.round((p[0] + 1) / 2 * (fw - 3)) + 1, py = fy + (int) Math.round((1 - p[1]) * (fh - 3)) + 1;
            g.fill(px - 1, py - 1, px + 1, py + 1, 0xFFFFFFFF);
        }
        int tx = fx + fw + 8;
        ui.text(t("Куда попадали", "Where hits landed", "Wo Treffer landeten"), tx, fy, 0xFFFFFFFF);
        String[] names = {BodyZone.HEAD.label(), BodyZone.BODY.label(), BodyZone.LEGS.label()};
        for (int i = 0; i < 3; i++) {
            int ly = fy + 12 + i * 11;
            ui.text(names[i], tx, ly, 0xFFB0B0B0);
            ui.textRight(counts[i] + "  (" + Math.round(100.0 * counts[i] / n) + "%)", x + w, ly, StatsView.evidenceColor(Evidence.CALCULATED));
        }
        if (ui.hover(fx, fy, w, fh)) ui.tooltip(t("Точка попадания на хитбоксе противника, как вы её видели: голова выше 1,5 бл., ноги ниже 0,75 бл. Рассчитано (хитбокс — коробка, а не модель).",
                "Hit point on the opponent's hitbox as you saw it: head above 1.5 bl., legs below 0.75 bl. Calculated (the hitbox is a box, not the model).",
                "Trefferpunkt auf der Hitbox des Gegners aus deiner Sicht: Kopf über 1,5 Bl., Beine unter 0,75 Bl. Berechnet (die Hitbox ist ein Quader, nicht das Modell)."));
        return fy + fh + 2;
    }

    private int kv(Ui ui, int x, int y, int w, String label, String value, int color) {
        int vw = font.width(value);
        ui.text(Draw.ellipsize(font, label, w - vw - 6), x, y, 0xFFB0B0B0);
        ui.textRight(value, x + w, y, color);
        return y + 11;
    }

    /** Running combo, big, while it lasts. */
    private int[] combo(Ui ui) {
        int c = ReplayAnalysis.comboAt(model, time);
        int w = font.width("88 " + t("комбо", "combo", "Combo")) + 8;
        if (c < 2 && !editMode) return new int[]{w, 12};
        String s = (c < 2 ? 3 : c) + " " + t("комбо", "combo", "Combo");
        ui.textCenter(s, w / 2, 2, c < 2 ? 0x80FFFFFF : c >= 5 ? 0xFFFFD050 : 0xFFFFFFFF);
        return new int[]{w, 12};
    }

    /** Last 1.5 s of movement of every player, at the feet. */
    private void trails(List<Replay3DState.Line> out) {
        for (UUID id : model.playersAt(time)) {
            int color = id.equals(model.self()) ? 0xC055FF55 : 0xC0FF5555;
            PoseEvent.Pose prev = null;
            for (long t = time - TRAIL_MS; t <= time; t += 50) {
                PoseEvent.Pose p = model.poseAt(id, t);
                if (p != null && prev != null) out.add(new Replay3DState.Line(prev.x(), prev.y() + 0.05, prev.z(), p.x(), p.y() + 0.05, p.z(), color));
                prev = p;
            }
        }
    }

    /** Line between the followed player and the nearest other one at waist height; colored by range. */
    private void spacingLine(List<Replay3DState.Line> out, UUID a, UUID b) {
        PoseEvent.Pose p = model.poseAt(a, time), q = model.poseAt(b, time);
        if (p == null || q == null) return;
        double d = ReplayAnalysis.spacing(model, a, b, time);
        out.add(new Replay3DState.Line(p.x(), p.y() + 0.9, p.z(), q.x(), q.y() + 0.9, q.z(), spacingColor(d)));
    }

    private static int spacingColor(double d) {
        return d <= 3.0 ? 0xFF55FF55 : d <= 3.5 ? 0xFFFFC040 : 0xFFAAAAAA;
    }

    /** A flash where a hit landed: a square on the target's hitbox side, fading out. */
    private void hitMarkers(List<Replay3DState.Quad> out) {
        UUID me = model.self();
        for (AttackEvent a : model.attacks()) {
            if (a.t() > time || time - a.t() > MARK_MS || a.outcome() != Outcome.HIT_CONFIRMED) continue;
            marker(out, a.target(), me, a.t(), a.type() == HitType.CRIT ? 0xFFFFD050 : 0xFF55FF55, a.hitU(), a.hitV());
        }
        for (IncomingHitEvent h : model.incoming()) {
            if (h.t() > time || time - h.t() > MARK_MS || h.attacker() == null) continue;
            marker(out, me, h.attacker(), h.t(), 0xFFFF5555, Double.NaN, Double.NaN);
        }
    }

    /** hitU/hitV: where on the hitbox (see BodyZone); unknown values put the marker at chest height in the middle. */
    private void marker(List<Replay3DState.Quad> out, UUID target, UUID from, long at, int color, double hitU, double hitV) {
        PoseEvent.Pose p = target == null ? null : model.poseAt(target, time), f = from == null ? null : model.poseAt(from, time);
        if (p == null) return;
        double dx = f == null ? 0 : f.x() - p.x(), dz = f == null ? 1 : f.z() - p.z(), len = Math.max(1e-6, Math.hypot(dx, dz));
        dx /= len;
        dz /= len;
        double h = p.has(PoseEvent.SNEAK) ? 1.5 : 1.8, r = 0.12;
        double u = Double.isFinite(hitU) ? hitU : 0, v = Double.isFinite(hitV) ? hitV : 0.67;
        // From the attacker's view +U is to the right: perpendicular to the line from attacker to target.
        double cx = p.x() + dx * 0.31 + dz * u * 0.3, cz = p.z() + dz * 0.31 - dx * u * 0.3, cy = p.y() + v * h;
        double px = -dz * r, pz = dx * r;
        int alpha = (int) (0xC0 * (1 - (time - at) / (double) MARK_MS));
        int c = (alpha << 24) | (color & 0xFFFFFF);
        out.add(new Replay3DState.Quad(new double[]{cx - px, cy - r, cz - pz, cx + px, cy - r, cz + pz, cx + px, cy + r, cz + pz, cx - px, cy + r, cz - pz}, c));
    }

    /** Water and lava as see-through surfaces: the replay has no world to run the fluid renderer in. */
    private List<Replay3DState.Quad> fluids(Map<Long, BlockState> states) {
        List<Replay3DState.Quad> out = new ArrayList<>();
        for (Map.Entry<Long, BlockState> e : states.entrySet()) {
            var fs = e.getValue().getFluidState();
            if (fs.isEmpty() || e.getValue().getRenderShape() == net.minecraft.world.level.block.RenderShape.MODEL) continue;
            long k = e.getKey();
            int x = Replay3D.keyX(k), y = Replay3D.keyY(k), z = Replay3D.keyZ(k);
            boolean lava = fs.is(net.minecraft.tags.FluidTags.LAVA);
            int color = lava ? 0xF0E0661A : 0x993F76E4;
            BlockState above = states.get(Replay3D.key(x, y + 1, z));
            boolean sameAbove = above != null && above.getFluidState().getType().isSame(fs.getType());
            double h = sameAbove ? 1.0 : Math.max(0.1, fs.getOwnHeight());
            if (!sameAbove) out.add(new Replay3DState.Quad(new double[]{x, y + h, z, x + 1, y + h, z, x + 1, y + h, z + 1, x, y + h, z + 1}, color));
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockState n = states.get(Replay3D.key(x + d.getStepX(), y, z + d.getStepZ()));
                if (n != null && (n.isSolidRender() || n.getFluidState().getType().isSame(fs.getType()))) continue;
                double x0 = x + (d.getStepX() > 0 ? 1 : 0), z0 = z + (d.getStepZ() > 0 ? 1 : 0);
                double x1 = d.getStepX() == 0 ? x0 + 1 : x0, z1 = d.getStepZ() == 0 ? z0 + 1 : z0;
                out.add(new Replay3DState.Quad(new double[]{x0, y, z0, x1, y, z1, x1, y + h, z1, x0, y + h, z0}, color));
            }
        }
        return out;
    }

    /** World point to GUI coordinates with the same camera as the 3D view; null when behind the camera. */
    private int[] project(double x, double y, double z) {
        org.joml.Matrix4f proj = new org.joml.Matrix4f().perspective(fov * (float) (Math.PI / 180), viewW / (float) height, 0.05f, 512f);
        org.joml.Quaternionf rot = Replay3DRenderer.rotation(lastRot[0], lastRot[1]).conjugate();
        org.joml.Vector3f v = new org.joml.Vector3f((float) (x - lastCam[0]), (float) (y - lastCam[1]), (float) (z - lastCam[2]));
        rot.transform(v);
        org.joml.Vector4f c = proj.transform(new org.joml.Vector4f(v, 1f));
        if (c.w <= 0.05f) return null;
        int sxp = (int) ((c.x / c.w + 1) / 2 * viewW);
        return sxp < 0 || sxp > viewW ? null : new int[]{viewX + sxp, (int) ((1 - c.y / c.w) / 2 * height)};
    }

    /** Text in the scene: spacing distance and the reach of fresh hits, placed by projecting into the view. */
    private void labels(Ui ui, UUID other) {
        if (!hud) return;
        if (on(Layer.SPACING) && other != null && follow != null) {
            PoseEvent.Pose p = model.poseAt(follow, time), q = model.poseAt(other, time);
            double d = ReplayAnalysis.spacing(model, follow, other, time);
            if (p != null && q != null && Double.isFinite(d)) {
                int[] s = project((p.x() + q.x()) / 2, (p.y() + q.y()) / 2 + 1.1, (p.z() + q.z()) / 2);
                if (s != null) tag(ui, Fmt.num(d, 2) + t(" бл.", " bl.", " Bl."), s[0], s[1], spacingColor(d));
            }
        }
        for (AttackEvent a : model.attacks()) {
            if (!on(Layer.LABELS)) break;
            if (a.t() > time || time - a.t() > MARK_MS || a.outcome() != Outcome.HIT_CONFIRMED || !Double.isFinite(a.reach())) continue;
            PoseEvent.Pose p = model.poseAt(a.target(), time);
            if (p == null) continue;
            int[] s = project(p.x(), p.y() + 2.3, p.z());
            BodyZone z = BodyZone.of(a);
            if (s != null) tag(ui, Fmt.num(a.reach(), 2) + (a.type() == HitType.CRIT ? " crit" : "") + (z != null ? " · " + z.label() : ""),
                    s[0], s[1], a.type() == HitType.CRIT ? 0xFFFFD050 : 0xFF55FF55);
        }
    }

    private void tag(Ui ui, String text, int x, int y, int color) {
        int w = font.width(text) + 6;
        Draw.round(ui.g, x - w / 2, y - 2, w, 11, 2, 0xB0000000);
        ui.textCenter(text, x, y, color);
    }

    /** Development screenshots: 1 first person, 2 overview, 3 free, 4 behind again with hidden HUD. */
    public void devCamera(int shot) {
        switch (shot) {
            case 1 -> {
                cam = Cam.FIRST;
                selectRel(1);
                off.remove(Layer.INVENTORY);
                overlayMenu = Boolean.getBoolean("combatdata.replayTestMenu");
                editMode = Boolean.getBoolean("combatdata.replayTestEdit");
                if (editMode) {
                    panelLeft = true;
                    places.put(Widget.COMBO, new Place(0.62f, 0.25f, 2.2f));
                    places.put(Widget.PLAYERS, new Place(0.70f, 0.05f, 0.8f));
                }
            }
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
        if (overlayMenu && k == GLFW.GLFW_KEY_ESCAPE) {
            overlayMenu = false;
            return true;
        }
        if (editMode && k == GLFW.GLFW_KEY_ESCAPE) {
            editMode = false;
            saveLayout();
            return true;
        }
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
            case GLFW.GLFW_KEY_O -> toggle(Layer.HITBOXES);
            case GLFW.GLFW_KEY_J -> toggle(Layer.RAYS);
            case GLFW.GLFW_KEY_U -> overlayMenu = !overlayMenu;
            case GLFW.GLFW_KEY_L -> {
                editMode = !editMode;
                overlayMenu = false;
                if (!editMode) saveLayout();
            }
            case GLFW.GLFW_KEY_H, GLFW.GLFW_KEY_F1 -> hud = !hud;
            case GLFW.GLFW_KEY_TAB -> toggle(Layer.ANALYSIS);
            case GLFW.GLFW_KEY_I -> toggle(Layer.INVENTORY);
            case GLFW.GLFW_KEY_T -> toggle(Layer.TRAILS);
            case GLFW.GLFW_KEY_G -> toggle(Layer.SPACING);
            case GLFW.GLFW_KEY_K -> addKey();
            case GLFW.GLFW_KEY_P -> togglePath();
            case GLFW.GLFW_KEY_BACKSPACE -> {
                path.removeLast();
                if (!path.usable()) pathPlaying = false;
            }
            case GLFW.GLFW_KEY_UP -> selectRel(-1);
            case GLFW.GLFW_KEY_DOWN -> selectRel(1);
            default -> {
                return super.keyPressed(event);
            }
        }
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (editMode && event.button() == 0) {
            for (int i = targets.size() - 1; i >= 0; i--) {
                Ui.Target tg = targets.get(i);
                if (tg.contains(event.x(), event.y())) {
                    tg.action().run();
                    return true;
                }
            }
            if (grabWidget(event.x(), event.y())) return true;
        }
        if (event.button() == 0 && (hud || overlayMenu)) {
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
        if (dragWidget != null) {
            dragTo(event.x(), event.y());
            return true;
        }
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
        if (dragWidget != null) {
            dragWidget = null;
            saveLayout();
        }
        scrubbing = false;
        dragging = false;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (editMode) {
            for (Widget w : Widget.values()) {
                int[] r = rects.get(w);
                if (r == null || mouseX < r[0] || mouseX >= r[0] + r[2] || mouseY < r[1] || mouseY >= r[1] + r[3]) continue;
                Place p = place(w);
                places.put(w, new Place(p.fx(), p.fy(), (float) Mth.clamp(p.scale() * (scrollY > 0 ? 1.1 : 1 / 1.1), 0.4, 3)));
                saveLayout();
                return true;
            }
        }
        if (on(Layer.ANALYSIS) && hud && mouseX >= panelX && mouseX < panelX + panelW && mouseY >= panelY && mouseY < panelY + panelH) {
            listScroll = Math.max(0, listScroll - (int) Math.signum(scrollY) * 3);
            return true;
        }
        double f = scrollY > 0 ? 0.85 : 1.18;
        switch (cam) {
            case ORBIT -> orbitDist = Mth.clamp(orbitDist * f, 2, 60);
            case THIRD -> thirdDist = Mth.clamp(thirdDist * f, 1.5, 20);
            case FIRST, FREE -> fov = (float) Mth.clamp(fov * f, 20, 110);
        }
        return true;
    }
}
