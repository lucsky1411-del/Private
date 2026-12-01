package dev.combatdata.client;

import dev.combatdata.CombatDataClient;
import dev.combatdata.core.Cdrec;
import dev.combatdata.core.Recording;
import dev.combatdata.ui.Replay3DScreen;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.nio.file.Path;

/**
 * Development only: with -Dcombatdata.replayTest=<file.cdrec> the game opens that recording in the 3D replay at
 * the title screen, takes a screenshot in every camera mode and quits. Does nothing without the property.
 */
public final class DevHooks {
    private static int phase, ticks;
    private static Replay3DScreen screen;

    private DevHooks() {
    }

    public static void register() {
        String path = System.getProperty("combatdata.replayTest");
        if (path == null) return;
        long at = Long.getLong("combatdata.replayTestAt", 2000);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> Safe.run("dev replay", () -> {
            try {
                tick(mc, Path.of(path), at);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }));
    }

    private static void tick(Minecraft mc, Path file, long at) throws Exception {
        if (phase == 0) {
            // Any first screen (title or the first-start accessibility screen) once loading is over.
            if (mc.screen == null || mc.getOverlay() != null || ++ticks < 40) return;
            Recording r = Cdrec.read(file);
            screen = new Replay3DScreen(mc.screen, r, at);
            mc.setScreen(screen);
            phase = 1;
            ticks = 0;
            return;
        }
        ticks++;
        // Skins and chunks of the GUI need a few frames; one screenshot per camera mode.
        if (ticks % 40 == 0) {
            int shot = ticks / 40;
            Screenshot.grab(mc.gameDirectory, "replay3d-" + shot + ".png", mc.getMainRenderTarget(), 1,
                    c -> CombatDataClient.LOG.info("[CD] dev screenshot {}", shot));
            if (shot >= 5) mc.stop();
            else screen.devCamera(shot);
        }
    }
}
