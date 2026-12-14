package io.schism.planc;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.sdl.SDLVideo.*;

/** Test-only Fabric entrypoint. Never packaged with the production mod. */
public final class PairFixture implements ClientModInitializer {
    private static final long SEED = 20261214L, SOAK_MS = 120000, INTERVAL_MS = 9250;
    private static final int SWITCHES = 12;
    private static final String ALPHA = "SchismTestA", BRAVO = "SchismTestB";
    private Path root, dir;
    private boolean alpha, launched, listenerScheduled, everVisible, ready, done;
    private volatile boolean configured;
    private volatile Throwable serverFailure;
    private long deadline, start;
    private Object original, connection;
    private int originalTicks, previousStep, actionTicks, actions, checks, menuAge;
    private int minHealth = Integer.MAX_VALUE;
    private double lowY, highY;
    private Vec3 from;
    private BlockPos block;
    private boolean oreStarted;
    private boolean formerVisible;
    private IntegratedServer hosted;
    private Item marker;
    private long serverStart;
    private int serverTicks, startServerTicksA, startServerTicksB, maxServerTicksA, maxServerTicksB;
    private Vec3 serverOriginA, serverOriginB;
    private double moveA, moveB;
    private BlockPos minedA, minedB;
    private Block nativeA, nativeB;
    private boolean brokenA, brokenB;
    private volatile boolean serverFinished;
    private int samples;
    private final int[] miningBase = {0, 0};

    @Override public void onInitializeClient() {
        String property = System.getProperty("schism.test");
        if (property == null) return;
        root = Path.of(property).toAbsolutePath().normalize();
        if (!root.getFileName().toString().startsWith("pair-")) throw new IllegalArgumentException("Not a test root");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(305);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try { tick(mc); }
            catch (Exception e) {
                e.printStackTrace();
                try { stamp("failure", e.toString()); } catch (IOException ignored) {}
                mc.stop();
            }
        });
    }

    private void tick(Minecraft mc) throws IOException {
        if (serverFailure != null) throw new IllegalStateException("Server fixture failed", serverFailure);
        if (has("failure") || has("stop")) { mc.stop(); return; }
        if (System.nanoTime() > deadline) {
            throw new IllegalStateException("Deadline: role=" + (alpha ? "A" : "B") + " launched=" + launched
                    + " ready=" + ready + " switches=" + previousStep + " actions=" + actions
                    + " screen=" + mc.gui.screen() + " player=" + mc.player);
        }
        if (!mc.isGameLoadFinished()) return;
        if (dir == null) {
            dir = mc.gameDirectory.toPath().toAbsolutePath().normalize();
            String role = dir.getFileName().toString();
            if (!root.equals(dir.getParent()) || !("A".equals(role) || "B".equals(role)))
                throw new IllegalStateException("Fixture may only use its own clean profiles");
            alpha = "A".equals(role);
            check(mc.getUser().getName().equals(alpha ? ALPHA : BRAVO), "Unexpected identity");
            mc.options.pauseOnLostFocus = false;
            marker = alpha ? Items.GOLD_INGOT : Items.COPPER_INGOT;
        }
        if (!launched) {
            if (!(mc.gui.screen() instanceof TitleScreen || mc.gui.screen() instanceof AccessibilityOnboardingScreen)
                    || mc.gui.overlay() != null) return;
            if (alpha) {
                check(!mc.getLevelSource().levelExists("Soak"), "Refusing to reuse world");
                log("Creating default noise Overworld, seed=" + SEED);
                launched = true;
                var settings = new LevelSettings("Soak", GameType.SURVIVAL,
                        new LevelSettings.DifficultySettings(net.minecraft.world.Difficulty.PEACEFUL, false, false),
                        false, WorldDataConfiguration.DEFAULT);
                mc.createWorldOpenFlows().createFreshLevel("Soak", settings,
                        new WorldOptions(SEED, true, false), WorldPresets::createNormalWorldDimensions, new TitleScreen());
            } else if (has("loopback")) {
                launched = true;
                String endpoint = read("loopback");
                check(endpoint.matches("127\\.0\\.0\\.1:[0-9]{1,5}"), "Unsafe test endpoint");
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(endpoint),
                        new ServerData("Schism loopback fixture", endpoint, ServerData.Type.OTHER), false, null);
            }
            return;
        }
        if (done) {
            if (Files.isRegularFile(root.resolve("A/result.txt")) && Files.isRegularFile(root.resolve("B/result.txt"))) {
                if (alpha) {
                    if (has("finish-B")) mc.stop();
                } else {
                    stamp("finish-B", "client complete");
                    mc.stop();
                }
            }
            return;
        }
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            if (ready && !done) throw new IllegalStateException("Dropped original game connection");
            if (mc.gui.screen() instanceof DisconnectedScreen) throw new IllegalStateException("Game disconnected during join");
            return;
        }
        if (alpha && !listenerScheduled) {
            hosted = mc.getSingleplayerServer();
            check(hosted != null, "A is not the world host");
            listenerScheduled = true;
            hosted.execute(() -> withServer(this::openLoopback));
        }
        if (alpha && !serverFinished && mc.player.tickCount % 5 == 0
                && (mc.gui.screen() == null || mc.gui.screen() instanceof SwitchScreen))
            hosted.execute(() -> withServer(this::serverPulse));
        var view = PlanC.current();
        if (view == null || view.online() != 2) {
            if (ready && !done) throw new IllegalStateException("Lost IPC peer during soak");
            return;
        }
        if (!has("setup")) return;

        boolean visible = (SDL_GetWindowFlags(mc.getWindow().handle()) & SDL_WINDOW_HIDDEN) == 0;
        if (visible != formerVisible || !everVisible && visible) {
            log("SDL " + (visible ? "shown" : "hidden") + " at " + System.currentTimeMillis()
                    + " tick " + mc.player.tickCount);
            formerVisible = visible;
            everVisible |= visible;
        }
        if (!ready) {
            if (!mc.player.onGround() || !mc.player.getInventory().getItem(0).is(marker)) return;
            original = mc.player;
            connection = mc.getConnection();
            originalTicks = mc.player.tickCount;
            stamp("ready-" + role(), (visible ? "visible" : "hidden") + " uuid=" + mc.player.getUUID());
            ready = true;
            log("Player ready: " + mc.player.getGameProfile() + " visible=" + visible);
        }
        check(original == mc.player && connection == mc.getConnection(), "Player/connection identity changed");
        check(mc.level.dimension() == Level.OVERWORLD && mc.player.isAlive(), "Player left natural Overworld");
        check(mc.getCameraEntity() == mc.player, "Vanilla camera bound to other player");
        minHealth = Math.min(minHealth, (int) mc.player.getHealth());
        if (!has("start")) return;
        if (start == 0) start = Long.parseLong(read("start"));
        long elapsed = System.currentTimeMillis() - start;
        if (elapsed < 0) return;

        int step = 0;
        while (step < SWITCHES && has("shown-" + (step + 1))) step++;
        if (step > previousStep) { previousStep = step; menuAge = 0; }
        int next = step + 1;
        if (next <= SWITCHES && has("pending-" + next)) {
            boolean expected = (next % 2 == 0) == alpha;
            if (!expected && !visible && PlanC.isHidden()) stamp("hidden-" + next, role());
            if (expected && visible && !PlanC.isHidden() && has("hidden-" + next)
                    && mc.gameRenderer.mainCamera().entity() == mc.player) {
                verifyHud(mc);
                stamp("shown-" + next, role() + " elapsedMs=" + elapsed + " tick=" + mc.player.tickCount);
                log("Switch ACK #" + next + " camera/HUD identity OK, elapsed " + elapsed + " ms");
            }
        }
        if (elapsed >= SOAK_MS && previousStep == SWITCHES && has("server-result")) {
            complete(mc, elapsed);
            return;
        }
        if (!visible) return;
        if (mc.gui.screen() instanceof PauseScreen) mc.gui.setScreen(null);
        if (mc.gui.screen() instanceof SwitchScreen selector) {
            if (++menuAge >= 3) {
                check(selector.isPauseScreen() == false, "Switch screen pauses world");
                press(mc, InputConstants.KEY_F6);
                press(mc, InputConstants.KEY_RETURN);
            }
            return;
        }
        if (actions < 1) {
            play(mc);
        }
        if (next <= SWITCHES && elapsed >= next * INTERVAL_MS && !has("pending-" + next)
                && mc.gui.screen() == null && mc.gameRenderer.mainCamera().entity() == mc.player) {
            stamp("pending-" + next, role() + " elapsedMs=" + elapsed);
            if ((next & 1) == 1) press(mc, InputConstants.KEY_Z);
            else {
                press(mc, InputConstants.KEY_F6);
                check(mc.gui.screen() instanceof SwitchScreen, "F6 did not open production selector");
            }
        }

    }

    private void play(Minecraft mc) throws IOException {
        if (from == null) {
            verifyHud(mc);
            if (mc.gui.screen() != null || !mc.player.onGround()) return;
            from = mc.player.position();
            highY = lowY = mc.player.getY();
            mc.player.setYRot(0.0f);
            mc.player.setXRot(0.0f);
        }
        actionTicks++;
        var player = mc.player;
        if (actionTicks == 1) KeyClick(mc.options.keyInventory);
        if (actionTicks == 4) {
            check(mc.gui.screen() instanceof InventoryScreen screen && screen.getMenu() == player.inventoryMenu,
                    "E did not open this player's own inventory");
            mc.gui.screen().onClose();
        }
        if (actionTicks == 5) KeyClick(mc.options.keyHotbarSlots[1]); // diamond shovel for natural snow/dirt
        if (mc.gui.screen() == null && !mc.mouseHandler.isMouseGrabbed()) mc.mouseHandler.grabMouse();
        if (actionTicks >= 7 && actionTicks <= 20) {
            mc.options.keyUp.setDown(true);
            mc.options.keyJump.setDown(actionTicks == 9);
            highY = Math.max(highY, player.getY());
        }
        if (actionTicks == 21) {
            mc.options.keyUp.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.player.setXRot(89.5f);
        }
        if (actionTicks >= 28) {
            if (block == null && mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                block = hit.getBlockPos().immutable();
                Block state = mc.level.getBlockState(block).getBlock();
                stamp("target-" + role(), block.getX() + "," + block.getY() + "," + block.getZ()
                        + "," + BuiltInRegistries.BLOCK.getKey(state));
                log("Aiming at natural " + BuiltInRegistries.BLOCK.getKey(state) + " " + block);
            }
            if (block != null && has("target-ok-" + role())) {
                if (!oreStarted) {
                    KeyClick(mc.options.keyAttack);
                    oreStarted = true;
                }
                mc.options.keyAttack.setDown(true);
                if (mc.level.getBlockState(block).isAir()) {
                    mc.options.keyAttack.setDown(false);
                    mc.player.setXRot(0f);
                    check(from.distanceTo(player.position()) > .75, "No local movement");
                    check(highY - lowY > .65, "No local jump");
                    actions = 1;
                    stamp("acted-" + role(), "horizontalMovement=" + player.position().subtract(from).horizontalDistance()
                            + " jump=" + (highY - lowY) + " inventoryOwner=true");
                    log("Vanilla move/jump/attack complete; waiting for server corroboration");
                }
            }
        }
        check(actionTicks < 155, "No completed natural block break for " + role() + " target=" + block);
    }

    private void verifyHud(Minecraft mc) {
        check(mc.getCameraEntity() == mc.player, "Wrong logical camera entity");
        check(mc.player.getGameProfile().name().equals(alpha ? ALPHA : BRAVO), "Wrong player identity");
        check(mc.player.getInventory().getItem(0).is(marker), "Wrong HUD/hotbar marker");
        check(mc.player.getHealth() > 0 && mc.player.getHealth() <= mc.player.getMaxHealth(), "HUD health invalid");
        checks++;
    }

    private void complete(Minecraft mc, long elapsed) throws IOException {
        if (done) return;
        check(checks >= 4 && actions == 1, "Insufficient visual-player or gameplay checks");
        int delta = mc.player.tickCount - originalTicks;
        check(delta > 2100, "Game tick delta too small: " + delta);
        Files.writeString(dir.resolve("result.txt"), role() + " elapsedMs=" + elapsed + " tickDelta=" + delta
                + " switchHudChecks=" + checks + " minHudHealth=" + minHealth + " identityUnchanged=true "
                + read("acted-" + role()));
        log("PASS " + Files.readString(dir.resolve("result.txt")));
        done = true;
    }

    private void openLoopback() throws IOException {
        check(!hosted.isPublished(), "Refusing to change published world");
        InetAddress loop = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        check(loop.isLoopbackAddress(), "Nonloopback listener refused");
        hosted.setUsesAuthentication(false);
        IOException last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            int port;
            try (var sock = new ServerSocket(0, 1, loop)) { port = sock.getLocalPort(); }
            try { hosted.getConnection().startTcpServerListener(loop, port); }
            catch (IOException e) { last = e; continue; }
            stamp("loopback", "127.0.0.1:" + port);
            Files.writeString(dir.resolve("spawned"), "ok");
            log("Private TCP bound only to " + loop.getHostAddress() + ":" + port);
            return;
        }
        throw new IOException("Loopback bind failed", last);
    }

    private void serverPulse() throws IOException {
        if (serverFinished) return;
        var list = hosted.getPlayerList();
        var a = list.getPlayerByName(ALPHA);
        var b = list.getPlayerByName(BRAVO);
        if (a == null || b == null) {
            if (configured) throw new IllegalStateException("Server lost a player after both joined");
            return;
        }
        check(list.getPlayerCount() == 2 && !a.getUUID().equals(b.getUUID()), "Unexpected or duplicate server player");
        check(a.level() == hosted.overworld() && b.level() == hosted.overworld(), "Different server worlds");
        check(hosted.overworld().getSeed() == SEED
                && hosted.overworld().getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator,
                "Expected natural Overworld generation");
        check(b.connection.getRemoteAddress() instanceof InetSocketAddress remote
                && remote.getAddress().isLoopbackAddress(), "B must join over real loopback TCP");
        if (!configured) {
            var p = a.blockPosition();
            prepare(a, naturalStrip(hosted.overworld(), p.getX(), p.getZ()), true);
            prepare(b, naturalStrip(hosted.overworld(), p.getX() + 15, p.getZ() + 5), false);
            serverOriginA = a.position();
            serverOriginB = b.position();
            configured = true;
            stamp("setup", "two server entities " + a.getUUID() + " and " + b.getUUID() + " in " + Level.OVERWORLD
                    + " seed=" + SEED + " noise generator");
            log("Same-world setup " + read("setup"));
        }
        if (serverStart == 0 && has("ready-A") && has("ready-B")) {
            serverStart = System.currentTimeMillis() + 1500;
            startServerTicksA = a.tickCount;
            startServerTicksB = b.tickCount;
            stamp("start", Long.toString(serverStart));
        }
        if (serverStart == 0) return;
        samples++;
        moveA = Math.max(moveA, serverOriginA.distanceTo(a.position()));
        moveB = Math.max(moveB, serverOriginB.distanceTo(b.position()));
        maxServerTicksA = a.tickCount - startServerTicksA;
        maxServerTicksB = b.tickCount - startServerTicksB;
        if (minedA == null && has("target-A")) {
            minedA = parseBlock(read("target-A"));
            nativeA = parseType(read("target-A"));
            check(a.level().getBlockState(minedA).is(nativeA), "A mining target was not naturally present on server");
            miningBase[0] = a.getStats().getValue(Stats.BLOCK_MINED, nativeA);
            stamp("target-ok-A", "natural block validated");
        }
        if (minedB == null && has("target-B")) {
            minedB = parseBlock(read("target-B"));
            nativeB = parseType(read("target-B"));
            check(b.level().getBlockState(minedB).is(nativeB), "B mining target was not naturally present on server");
            miningBase[1] = b.getStats().getValue(Stats.BLOCK_MINED, nativeB);
            stamp("target-ok-B", "natural block validated");
        }
        if (minedA != null && a.level().getBlockState(minedA).isAir()
                && a.getStats().getValue(Stats.BLOCK_MINED, nativeA) > miningBase[0]) brokenA = true;
        if (minedB != null && b.level().getBlockState(minedB).isAir()
                && b.getStats().getValue(Stats.BLOCK_MINED, nativeB) > miningBase[1]) brokenB = true;

        long age = System.currentTimeMillis() - serverStart;
        if (age >= SOAK_MS && has("shown-" + SWITCHES)) {
            check(brokenA && brokenB, "Server did not confirm both VANILLA block breaks: " + brokenA + "," + brokenB);
            check(moveA > .75 && moveB > .75 && maxServerTicksA > 2100 && maxServerTicksB > 2100,
                    "Insufficient server movement or ticks");
            stamp("server-result", read("setup") + " elapsedMs=" + age + " switchAcks=" + SWITCHES
                    + " serverSamples=" + samples + " serverTickDeltas=" + maxServerTicksA + "," + maxServerTicksB
                    + " maxTravelA=" + moveA + " maxTravelB=" + moveB + " bothAttributedMinedBlocks=true "
                    + read("target-A") + " " + read("target-B"));
            log("SERVER PASS " + read("server-result"));
            serverFinished = true;
        }
    }

    private static void prepare(ServerPlayer p, BlockPos spot, boolean a) {
        p.teleportTo(spot.getX() + .5, spot.getY() + .01, spot.getZ() + .5);
        p.setYRot(0);
        p.getInventory().setItem(0, new ItemStack(a ? Items.GOLD_INGOT : Items.COPPER_INGOT));
        p.getInventory().setItem(1, new ItemStack(Items.DIAMOND_SHOVEL));
        p.setHealth(a ? 18 : 16);
        p.inventoryMenu.broadcastChanges();
    }

    private static BlockPos naturalStrip(net.minecraft.server.level.ServerLevel level, int x, int z) {
        for (int ring = 0; ring <= 35; ring++) for (int dx = -ring; dx <= ring; dx++) {
            for (int dz = -ring; dz <= ring; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                int xx = x + dx, zz = z + dz;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xx, zz);
                var base = new BlockPos(xx, y, zz);
                boolean safe = true;
                for (int j = 0; j < 6; j++) {
                    var q = base.offset(0, 0, j);
                    var floor = level.getBlockState(q.below());
                    if ((!floor.is(Blocks.GRASS_BLOCK) && !floor.is(Blocks.DIRT) && !floor.is(Blocks.SAND)
                            && !floor.is(Blocks.SNOW_BLOCK) && !floor.is(Blocks.GRAVEL))
                            || !passable(level.getBlockState(q)) || !level.getBlockState(q.above()).isAir()) {
                        safe = false;
                        break;
                    }
                }
                if (safe) return base;
            }
        }
        throw new IllegalStateException("No natural safe strip near spawn");
    }

    private static boolean passable(net.minecraft.world.level.block.state.BlockState s) {
        return s.isAir() || s.is(Blocks.SNOW) && s.getValue(SnowLayerBlock.LAYERS) <= 2;
    }

    private static BlockPos parseBlock(String line) {
        var f = line.split(",");
        return new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
    }
    private static Block parseType(String line) {
        return BuiltInRegistries.BLOCK.getValue(net.minecraft.resources.Identifier.parse(line.split(",")[3]));
    }

    private void withServer(IOAction action) {
        if (serverFailure != null) return;
        try { action.run(); } catch (Throwable t) { serverFailure = t; }
    }
    @FunctionalInterface interface IOAction { void run() throws IOException; }
    private String role() { return alpha ? "A" : "B"; }
    private boolean has(String name) { return Files.isRegularFile(root.resolve(name)); }
    private String read(String name) throws IOException { return Files.readString(root.resolve(name)).trim(); }
    private synchronized void stamp(String name, String value) throws IOException {
        if (has(name)) return;
        var temp = Files.createTempFile(root, ".evidence-", ".tmp");
        Files.writeString(temp, value);
        Files.move(temp, root.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    }
    private static void check(boolean b, String msg) { if (!b) throw new IllegalStateException(msg); }
    private void log(String msg) { System.out.println("[C-SOAK] " + role() + " " + msg); }
    private static void press(Minecraft mc, int code) {
        mc.keyboardHandler.keyPress(mc.getWindow().handle(), InputConstants.PRESS, new KeyEvent(code, 0, 0));
    }
    private static void KeyClick(net.minecraft.client.KeyMapping key) {
        net.minecraft.client.KeyMapping.click(key.getDefaultKey());
    }
}
