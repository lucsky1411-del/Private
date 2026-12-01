package dev.combatdata.ui;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.state.pip.PictureInPictureRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/** One frame of the 3D replay for the picture-in-picture renderer: camera, players, blocks and overlay lines. */
public record Replay3DState(int x0, int y0, int x1, int y1, ScreenRectangle scissorArea, Scene scene)
        implements PictureInPictureRenderState {
    @Override
    public float scale() {
        return 1f;
    }

    @Override
    public ScreenRectangle bounds() {
        return PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissorArea);
    }

    /** A block with the faces to draw (bit per Direction ordinal); hidden faces are skipped. */
    public record BlockDraw(BlockState state, int x, int y, int z, int faces) {
    }

    /** A world-space line segment, ARGB color. */
    public record Line(double x1, double y1, double z1, double x2, double y2, double z2, int color) {
    }

    /** A flat, see-through quad (water, lava, markers): four corners in order, ARGB color. */
    public record Quad(double[] corners, int color) {
    }

    /** Camera at (cx, cy, cz) looking along yaw/pitch (Minecraft degrees), vertical field of view in degrees. */
    public record Scene(double cx, double cy, double cz, float yaw, float pitch, float fov,
                        List<AvatarRenderState> players, List<BlockDraw> blocks, List<Line> lines,
                        List<Quad> quads) {
    }
}
