package io.schism.planc;

import com.mojang.blaze3d.platform.Window;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.sdl.SDLVideo.*;

/** All Minecraft and SDL access stays on the client thread. */
public final class PlanC implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("Schism-C");
    private static Board board;
    private static Board.View view;
    private static boolean hidden, cycle, resumeMouse;
    private static long lastContact, nextPoll;

    @Override public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(mc -> {
            try {
                board = Board.join(System.getProperty("schism.group", "default"), mc.gameDirectory.toPath());
                lastContact = System.nanoTime();
                LOG.info("[PLAN-C] Started pid={}", ProcessHandle.current().pid());
            } catch (IOException | RuntimeException e) {
                LOG.error("[PLAN-C] Cannot join local group; staying visible", e);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(PlanC::tick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> close());
    }

    public static boolean isHidden() { return hidden; }
    public static Board.View current() { return view; }

    /** Same entry point for F8 and the isolated integration test. */
    public static boolean cycle() {
        if (board == null || hidden || view == null || !view.selected()) return false;
        cycle = true;
        return true;
    }

    private static void tick(Minecraft mc) {
        if (board == null || !mc.isGameLoadFinished()) return;
        long now = System.nanoTime();
        if (!cycle && now < nextPoll) return;
        try {
            var response = board.poll(cycle);
            if (response.isEmpty()) {
                if (now - lastContact > TimeUnit.SECONDS.toNanos(5))
                    throw new IOException("Local controller did not respond");
                return;
            }
            lastContact = now;
            nextPoll = now + TimeUnit.MILLISECONDS.toNanos(75);
            cycle = false;
            var state = response.get();
            if (state.selected() == hidden) setVisible(mc, state.selected());
            if (!state.equals(view)) {
                LOG.info("[PLAN-C] slot={} peers={} visible={} playerTicks={}",
                        state.slot(), state.online(), !hidden, mc.player == null ? -1 : mc.player.tickCount);
            }
            view = state;
        } catch (IOException | RuntimeException e) {
            LOG.error("[PLAN-C] Group unavailable; returning to independent mode", e);
            close();
            if (hidden) {
                hidden = false;
                SDL_ShowWindow(mc.getWindow().handle());
            }
        }
    }

    private static void setVisible(Minecraft mc, boolean visible) throws IOException {
        Window window = mc.getWindow();
        long handle = window.handle();
        if (!visible) {
            if ((SDL_GetWindowFlags(handle) & SDL_WINDOW_FULLSCREEN) != 0)
                throw new IOException("Switch in windowed mode, not fullscreen");
            resumeMouse = mc.mouseHandler.isMouseGrabbed();
            KeyMapping.releaseAll();
            mc.mouseHandler.releaseMouse();
            if (!SDL_HideWindow(handle)) throw new IOException("SDL refused to hide the window");
            hidden = true;
        } else {
            if (!SDL_ShowWindow(handle)) throw new IOException("SDL refused to show the window");
            hidden = false;
            SDL_RaiseWindow(handle);
            if (resumeMouse && mc.gui.screen() == null && mc.player != null && window.isFocused())
                mc.mouseHandler.grabMouse();
        }
    }

    private static void close() {
        if (board != null) {
            try { board.close(); }
            catch (IOException e) { LOG.warn("[PLAN-C] Lease release failed", e); }
        }
        board = null;
        view = null;
        cycle = false;
    }
}
