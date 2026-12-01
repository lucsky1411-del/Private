package dev.combatdata.ui;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.CachedPerspectiveProjectionMatrixBuffer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Draws the 3D replay into the GUI texture: a perspective camera, the recorded blocks (only faces that can be seen)
 * and the players with their skins, armor and items, rendered by Minecraft's own player renderer.
 */
public final class Replay3DRenderer extends PictureInPictureRenderer<Replay3DState> {
    private static final int FULL_BRIGHT = 0xF000F0;
    private static final Direction[] DIRS = Direction.values();
    private final CachedPerspectiveProjectionMatrixBuffer projection =
            new CachedPerspectiveProjectionMatrixBuffer("combatdata replay", 0.05f, 512f);

    public Replay3DRenderer(MultiBufferSource.BufferSource bufferSource) {
        super(bufferSource);
    }

    @Override
    public Class<Replay3DState> getRenderStateClass() {
        return Replay3DState.class;
    }

    @Override
    protected String getTextureLabel() {
        return "combatdata replay";
    }

    /** Camera rotation as vanilla builds it (Camera.setRotation). */
    static Quaternionf rotation(float yaw, float pitch) {
        return new Quaternionf().rotationYXZ((float) Math.PI - yaw * ((float) Math.PI / 180f), -pitch * ((float) Math.PI / 180f), 0f);
    }

    @Override
    protected void renderToTexture(Replay3DState state, PoseStack ignored) {
        Minecraft mc = Minecraft.getInstance();
        Replay3DState.Scene s = state.scene();
        int gs = Math.max(1, (int) Math.round(mc.getWindow().getGuiScale()));
        int w = Math.max(1, (state.x1() - state.x0()) * gs), h = Math.max(1, (state.y1() - state.y0()) * gs);
        RenderSystem.setProjectionMatrix(projection.getBuffer(w, h, s.fov()), ProjectionType.PERSPECTIVE);
        // The level light directions are only written when a world loads (and are the nether's in the nether):
        // use overworld daylight for the replay and put the level's own back afterwards.
        Lighting lighting = mc.gameRenderer.getLighting();
        lighting.updateLevel(net.minecraft.world.level.dimension.DimensionType.CardinalLightType.DEFAULT);
        lighting.setupFor(Lighting.Entry.LEVEL);
        Quaternionf rot = rotation(s.yaw(), s.pitch());
        // The view rotation goes on the model-view matrix like in the world renderer, so normals stay in world
        // space and the level lighting lights the faces the same way the game does.
        org.joml.Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.mul(new org.joml.Matrix4f().rotation(rot.conjugate(new Quaternionf())));
        PoseStack ps = new PoseStack();

        blocks(mc, s, ps);
        lines(s, ps);

        CameraRenderState cam = new CameraRenderState();
        cam.orientation = rot;
        cam.pos = new Vec3(s.cx(), s.cy(), s.cz());
        cam.initialized = true;
        FeatureRenderDispatcher features = mc.gameRenderer.getFeatureRenderDispatcher();
        for (AvatarRenderState a : s.players()) {
            a.distanceToCameraSq = (a.x - s.cx()) * (a.x - s.cx()) + (a.y - s.cy()) * (a.y - s.cy()) + (a.z - s.cz()) * (a.z - s.cz());
            mc.getEntityRenderDispatcher().submit(a, cam, a.x - s.cx(), a.y - s.cy(), a.z - s.cz(), ps, features.getSubmitNodeStorage());
        }
        features.renderAllFeatures();
        // See-through quads (water, markers) last: they do not write depth, so anything drawn after would cover them.
        bufferSource.endBatch();
        quads(s, ps);
        // Draw the rest while the view matrix is still set.
        bufferSource.endBatch();
        view.popMatrix();
        if (mc.level != null) lighting.updateLevel(mc.level.dimensionType().cardinalLightType());
    }

    private void blocks(Minecraft mc, Replay3DState.Scene s, PoseStack ps) {
        var dispatcher = mc.getBlockRenderer();
        var colors = mc.getBlockColors();
        RandomSource random = RandomSource.create(42L);
        for (Replay3DState.BlockDraw b : s.blocks()) {
            if (b.state().getRenderShape() != RenderShape.MODEL) continue;
            BlockStateModel model = dispatcher.getBlockModel(b.state());
            VertexConsumer vc = bufferSource.getBuffer(ItemBlockRenderTypes.getRenderType(b.state()));
            ps.pushPose();
            ps.translate(b.x() - s.cx(), b.y() - s.cy(), b.z() - s.cz());
            PoseStack.Pose pose = ps.last();
            random.setSeed(42L);
            for (BlockModelPart part : model.collectParts(random)) {
                for (Direction d : DIRS) {
                    if ((b.faces() & (1 << d.ordinal())) == 0) continue;
                    quads(pose, vc, part.getQuads(d), b, colors);
                }
                quads(pose, vc, part.getQuads(null), b, colors);
            }
            ps.popPose();
        }
    }

    private static void quads(PoseStack.Pose pose, VertexConsumer vc, java.util.List<BakedQuad> list, Replay3DState.BlockDraw b,
                              net.minecraft.client.color.block.BlockColors colors) {
        for (BakedQuad q : list) {
            float r = 1, g = 1, bl = 1;
            if (q.isTinted()) {
                int c = tint(colors, b.state(), q.tintIndex());
                r = (c >> 16 & 0xFF) / 255f;
                g = (c >> 8 & 0xFF) / 255f;
                bl = (c & 0xFF) / 255f;
            }
            float shade = q.shade() ? shade(q.direction()) : 1f;
            vc.putBulkData(pose, q, r * shade, g * shade, bl * shade, 1f, FULL_BRIGHT, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
        }
    }

    /**
     * Tint without a world: block colors need a biome for grass, leaves and water and return -1 without one, which
     * would leave them grey. Use the plains defaults instead.
     */
    private static int tint(net.minecraft.client.color.block.BlockColors colors, net.minecraft.world.level.block.state.BlockState st, int index) {
        int c = colors.getColor(st, null, null, index);
        if (c != -1) return c;
        String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
        if (id.contains("water")) return 0x3F76E4;
        if (id.equals("birch_leaves")) return net.minecraft.world.level.FoliageColor.FOLIAGE_BIRCH;
        if (id.equals("spruce_leaves")) return net.minecraft.world.level.FoliageColor.FOLIAGE_EVERGREEN;
        if (id.contains("leaves") || id.equals("vine")) return net.minecraft.world.level.FoliageColor.FOLIAGE_DEFAULT;
        return net.minecraft.world.level.GrassColor.getDefaultColor();
    }

    /** The same per-face shading the world uses, so blocks read as 3D without lighting. */
    private static float shade(Direction d) {
        return switch (d) {
            case UP -> 1f;
            case DOWN -> 0.5f;
            case NORTH, SOUTH -> 0.8f;
            case EAST, WEST -> 0.6f;
        };
    }

    private void lines(Replay3DState.Scene s, PoseStack ps) {
        if (s.lines().isEmpty()) return;
        VertexConsumer vc = bufferSource.getBuffer(RenderTypes.lines());
        PoseStack.Pose pose = ps.last();
        for (Replay3DState.Line l : s.lines()) {
            float x1 = (float) (l.x1() - s.cx()), y1 = (float) (l.y1() - s.cy()), z1 = (float) (l.z1() - s.cz());
            float x2 = (float) (l.x2() - s.cx()), y2 = (float) (l.y2() - s.cy()), z2 = (float) (l.z2() - s.cz());
            Vector3f n = new Vector3f(x2 - x1, y2 - y1, z2 - z1);
            if (n.lengthSquared() < 1e-8f) continue;
            n.normalize();
            vc.addVertex(pose, x1, y1, z1).setColor(l.color()).setNormal(pose, n).setLineWidth(2f);
            vc.addVertex(pose, x2, y2, z2).setColor(l.color()).setNormal(pose, n).setLineWidth(2f);
        }
    }

    private void quads(Replay3DState.Scene s, PoseStack ps) {
        if (s.quads().isEmpty()) return;
        VertexConsumer vc = bufferSource.getBuffer(RenderTypes.debugQuads());
        PoseStack.Pose pose = ps.last();
        for (Replay3DState.Quad q : s.quads()) {
            double[] c = q.corners();
            for (int i = 0; i < 4; i++) {
                vc.addVertex(pose, (float) (c[i * 3] - s.cx()), (float) (c[i * 3 + 1] - s.cy()), (float) (c[i * 3 + 2] - s.cz())).setColor(q.color());
            }
        }
    }

    @Override
    public void close() {
        super.close();
        projection.close();
    }
}
