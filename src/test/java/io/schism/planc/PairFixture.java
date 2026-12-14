package io.schism.planc;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.sdl.SDLVideo.*;

/** Only loaded by verifyClients. Never shipped in the user mod. */
public final class PairFixture implements ClientModInitializer {
    private Path root, dir, other;
    private int phase, initialTicks, readyTicks, hiddenTicks;
    private long deadline;
    private double floor, peak = -1000;
    private volatile double serverY = -1000;
    private volatile boolean dropped;
    private Object originalPlayer, originalConnection;
    private boolean startedVisible;
    private String role;

    @Override public void onInitializeClient() {
        if (System.getProperty("schism.test") == null) return;
        root = Path.of(System.getProperty("schism.test")).toAbsolutePath().normalize();
        if (!root.getFileName().toString().startsWith("pair-")) throw new IllegalArgumentException("Not a test root");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(205);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try { advance(mc); }
            catch (Exception e) {
                e.printStackTrace();
                phase = 100;
                mc.stop();
            }
        });
    }

    private void advance(Minecraft mc) throws IOException {
        if (phase == 100) return;
        if (Files.exists(root.resolve("stop")) || System.nanoTime() > deadline) {
            log("timeout/aborted: phase=" + phase + " screen=" + mc.gui.screen());
            phase = 100;
            mc.stop();
            return;
        }
        if (!mc.isGameLoadFinished()) return;
        if (phase == 0) {
            dir = mc.gameDirectory.toPath().toAbsolutePath().normalize();
            role = dir.getFileName().toString();
            if (!dir.getParent().equals(root) || !(role.equals("A") || role.equals("B")))
                throw new IllegalStateException("Only paired test profiles may run the fixture");
            other = root.resolve(role.equals("A") ? "B" : "A");
            if (!(mc.gui.screen() instanceof TitleScreen || mc.gui.screen() instanceof AccessibilityOnboardingScreen)
                    || mc.gui.overlay() != null) return;
            if (mc.getLevelSource().levelExists("Fixture")) throw new IllegalStateException("Never reuse a world");
            phase = 1;
            log("Creating disposable flat world");
            var settings = new LevelSettings("Fixture", GameType.SURVIVAL,
                    LevelSettings.DifficultySettings.DEFAULT, false, WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel("Fixture", settings,
                    new WorldOptions(154, false, false), WorldPresets::createTestWorldDimensions, new TitleScreen());
            return;
        }
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) return;
        if (mc.mouseHandler.isMouseGrabbed()) mc.mouseHandler.releaseMouse();
        if (mc.gui.screen() instanceof PauseScreen && !PlanC.isHidden()) mc.gui.setScreen(null);
        var v = PlanC.current();
        if (v == null) return;
        boolean visible = (SDL_GetWindowFlags(mc.getWindow().handle()) & SDL_WINDOW_HIDDEN) == 0;
        if (phase == 1) {
            if (mc.player.onGround() && !Files.exists(dir.resolve("spawned"))) {
                log("Spawned safely in local world");
                Files.writeString(dir.resolve("spawned"), "ok");
            }
            if (v.online() != 2 || !mc.player.onGround() || mc.gui.screen() != null
                    || visible != v.selected() || visible == PlanC.isHidden()) return;
            if (++readyTicks < 30) return;
            originalPlayer = mc.player;
            originalConnection = mc.getConnection();
            initialTicks = mc.player.tickCount;
            startedVisible = visible;
            Files.writeString(dir.resolve("ready"), Boolean.toString(visible));
            log("READY visible=" + visible + " slot=" + v.slot() + " ticks=" + initialTicks);
            phase = 2;
            return;
        }
        if (mc.player != originalPlayer || mc.getConnection() != originalConnection)
            throw new IllegalStateException("Player or connection was replaced during switch");
        if (phase == 2) {
            if (!Files.exists(other.resolve("ready"))) return;
            if (Boolean.toString(startedVisible).equals(Files.readString(other.resolve("ready"))))
                throw new IllegalStateException("Expected exactly one initially visible window");
            if (startedVisible) pressF8(mc);
            phase = 3;
            return;
        }
        if (phase == 3) {
            if (visible == startedVisible || visible != v.selected() || visible == PlanC.isHidden()) return;
            log("SWITCH verified by SDL: visible=" + visible);
            Files.writeString(dir.resolve("switched"), Boolean.toString(visible));
            phase = 4;
            return;
        }
        if (phase == 4 && Files.exists(other.resolve("switched"))) {
            if (startedVisible) {
                if (visible || !PlanC.isHidden()) throw new IllegalStateException("Lost background state");
                if (mc.isPaused()) throw new IllegalStateException("Background game paused");
                if (++hiddenTicks == 20) {
                    floor = mc.player.getY();
                    var uuid = mc.player.getUUID();
                    var server = mc.getSingleplayerServer();
                    server.execute(() -> {
                        var p = server.getPlayerList().getPlayer(uuid);
                        p.teleportTo(p.getX(), p.getY() + 6.0, p.getZ());
                        dropped = true;
                    });
                }
                if (!dropped) return;
                peak = Math.max(peak, mc.player.getY());
                if (peak < floor + 4 || !mc.player.onGround() || Math.abs(mc.player.getY() - floor) > .05) return;
                var server = mc.getSingleplayerServer();
                var uuid = mc.player.getUUID();
                if (Math.abs(serverY - floor) > .05) {
                    server.execute(() -> serverY = server.getPlayerList().getPlayer(uuid).getY());
                    return;
                }
                log("FALL floor=" + floor + " peak=" + peak + " landed=" + mc.player.getY()
                        + " serverY=" + serverY + " hiddenTicks=" + hiddenTicks);
                Files.writeString(dir.resolve("landed"), "ok");
            } else {
                if (!Files.exists(other.resolve("landed"))) return;
                if (!visible || PlanC.isHidden()) throw new IllegalStateException("Second window not active");
                pressF8(mc);
            }
            phase = 5;
            return;
        }
        if (phase == 5 && visible == startedVisible && visible == v.selected() && visible != PlanC.isHidden()) {
            int ticks = mc.player.tickCount - initialTicks;
            if (ticks < 15) throw new IllegalStateException("Player did not tick through switch");
            String result = "pid=" + ProcessHandle.current().pid() + " SDL " + startedVisible + " -> "
                    + !startedVisible + " -> " + visible + " playerTickDelta=" + ticks + " samePlayerAndConnection=true"
                    + (startedVisible ? " hiddenTicks=" + hiddenTicks + " floor=" + floor + " peak=" + peak
                    + " playerY=" + mc.player.getY() + " serverY=" + serverY : "");
            log("PASS " + result);
            Files.writeString(dir.resolve("result.txt"), result);
            phase = 6;
        }
        if (phase == 6 && Files.exists(other.resolve("result.txt"))) {
            phase = 100;
            mc.stop();
        }
    }

    private static void pressF8(Minecraft mc) {
        mc.keyboardHandler.keyPress(mc.getWindow().handle(), InputConstants.PRESS,
                new KeyEvent(InputConstants.KEY_F8, 0, 0));
    }

    private void log(String text) { System.out.println("[C-TEST] " + role + ": " + text); }
}
