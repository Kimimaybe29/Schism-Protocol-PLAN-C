package io.schism.planc;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.stats.Stats;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;

import static org.lwjgl.sdl.SDLVideo.*;

/** One fixed localhost endpoint; no hosting, authentication, admin APIs or server changes. */
public final class ExistingServerSoak implements ClientModInitializer {
    private static final String ENDPOINT = "127.0.0.1:25565";
    private static final String A = "SchismC1", B = "SchismC2";
    private static final long SECOND = 1_000_000_000L, DURATION = 300 * SECOND, HOLD = 15 * SECOND;
    private static final int MAX_PHASES = 16;
    private Path root, profile;
    private final boolean targeted = Boolean.getBoolean("schism.existingTargeted");
    private boolean first, joining, ready, finished, lastShown;
    private long deadline, start, phaseStart;
    private int tickStart, checks, phaseCount, forwardPhases, backPhases, lastPhase = -1, switchStage;
    private int controlTicks, contiguousTicks, minContiguous = Integer.MAX_VALUE;
    private Object originalPlayer, originalConnection;
    private UUID playerId, peerId;
    private Vec3 origin, riseAt, lastPosition, phaseOrigin;
    private final Set<String> visitedChunks = new HashSet<>();
    private final Set<String> occupiedLoadedChunks = new HashSet<>();
    private final Set<String> receivedChunks = new HashSet<>();
    private final Set<String> forwardChunks = new HashSet<>(), backwardChunks = new HashSet<>();
    private float baselineYaw;
    private final Map<Long, Integer> cellsVisited = new HashMap<>();
    private final ArrayDeque<BlockPos> waypoints = new ArrayDeque<>();
    private long lastCell = Long.MIN_VALUE;
    private double trajectory, phaseDistance, furthest, actualJump, takeoff, maxForward, maxBackward;
    private int jumpTimer, currentMiningTick, beforeMined;
    private long nextStat;
    private boolean holdDone, backwards, digging, awaitingStat, mined;
    private BlockPos target;
    private Block targetType;
    private String minedEvidence = "not attempted";
    private static final Set<Block> NATURAL_LOOSE = Set.of(Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.SNOW, Blocks.SNOW_BLOCK);

    @Override public void onInitializeClient() {
        String marker = System.getProperty("schism.existing");
        if (marker == null) return;
        root = Path.of(marker).toAbsolutePath().normalize();
        if (!root.getFileName().toString().matches("pair-existing-[A-Za-z0-9_-]+"))
            throw new IllegalArgumentException("Fixture requires a disposable pair-existing profile");
        deadline = System.nanoTime() + 490 * SECOND;
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try { tick(mc); }
            catch (Exception e) {
                release(mc);
                log("FAIL " + e);
                try { stamp("failure-" + role(), e.toString()); } catch (IOException ignored) {}
                mc.stop();
            }
        });
    }

    private void tick(Minecraft mc) throws IOException {
        if (has("stop") || has("failure-A") || has("failure-B")) { release(mc); mc.stop(); return; }
        long now = System.nanoTime();
        check(now < deadline, "Deadline: ready=" + ready + " phase=" + lastPhase + " screen="
                + (mc.gui.screen() == null ? "(none)" : mc.gui.screen().getClass().getSimpleName())
                + " actions=" + phaseCount);
        if (finished) {
            release(mc);
            if (has("result-A") && has("result-B")) {
                if (first) {
                    if (has("finish-B")) mc.stop();
                } else {
                    stamp("finish-B", "guest completed");
                    mc.stop();
                }
            }
            return;
        }
        if (!mc.isGameLoadFinished()) return;
        if (profile == null) {
            profile = mc.gameDirectory.toPath().toAbsolutePath().normalize();
            first = profile.getFileName().toString().equals("A");
            check(profile.getParent().equals(root) && (first || profile.getFileName().toString().equals("B")),
                    "Wrong game directory");
            check(mc.getUser().getName().equals(name()), "Refusing any other Minecraft identity");
            mc.options.pauseOnLostFocus = false;
        }
        if (!joining) {
            if (!(mc.gui.screen() instanceof TitleScreen || mc.gui.screen() instanceof AccessibilityOnboardingScreen)
                    || mc.gui.overlay() != null) return;
            joining = true;
            log("Connecting only to " + ENDPOINT + " as " + name());
            ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString(ENDPOINT),
                    new ServerData("Requested local test server", ENDPOINT, ServerData.Type.OTHER), false, null);
            return;
        }
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            check(!ready && !(mc.gui.screen() instanceof DisconnectedScreen),
                    "Offline connection rejected or disconnected; no authentication retry");
            return;
        }
        check(mc.level.dimension() == Level.OVERWORLD, "Expected existing Overworld");
        check(mc.getSingleplayerServer() == null, "Fixture must never host a world");
        var remote = mc.getConnection().getConnection().getRemoteAddress();
        check(remote instanceof InetSocketAddress sa && sa.getAddress().getHostAddress().equals("127.0.0.1")
                && sa.getPort() == 25565, "Connection is not the fixed local endpoint");
        if (!ready) {
            if (!mc.player.onGround()) return;
            check(mc.player.getGameProfile().name().equals(name()), "Unexpected server username");
            check(mc.gameMode.getPlayerMode().isSurvival(), "Safety gate: tester may only act in Survival");
            originalPlayer = mc.player;
            originalConnection = mc.getConnection();
            playerId = mc.player.getUUID();
            origin = lastPosition = mc.player.position();
            baselineYaw = first ? 0 : 180;
            tickStart = mc.player.tickCount;
            ready = true;
            stamp("ready-" + role(), playerId.toString());
            if (first) Files.writeString(profile.resolve("existing-ready"), "ready");
            log("Own survival join verified. endpoint=" + ENDPOINT + " uuid=" + playerId
                    + " initialLoadedChunks=" + mc.level.getChunkSource().getLoadedChunksCount());
        }
        check(originalPlayer == mc.player && originalConnection == mc.getConnection(), "Original player/connection changed");
        check(mc.player.isAlive(), "Player died; refusing respawn or further actions");
        check(mc.gameMode.getPlayerMode().isSurvival(), "Survival permission changed");
        check(mc.getCameraEntity() == mc.player, "Camera switched to unexpected entity");
        boolean shown = (SDL_GetWindowFlags(mc.getWindow().handle()) & SDL_WINDOW_HIDDEN) == 0;
        if (shown != lastShown) log("SDL " + (shown ? "shown" : "hidden") + " at " + System.currentTimeMillis());
        lastShown = shown;
        if (!has("ready-" + opposite())) return;
        if (peerId == null) peerId = UUID.fromString(read("ready-" + opposite()));
        check(!playerId.equals(peerId), "Two distinct players required");
        var peer = mc.getConnection().getPlayerInfo(peerId);
        if (peer == null) {
            check(start == 0, "Peer left own Minecraft player-info during the soak");
            return;
        }
        check(peer.getProfile().name().equals(first ? B : A), "Another player occupies peer marker");
        if (!has("both")) {
            if (!first) return;
            stamp("both", "two UUIDs in client player-info at " + ENDPOINT);
        }
        if (start == 0) {
            start = now;
            log("MONOTONIC SOAK START; own and peer server player-info verified on same endpoint");
        }
        trackedMovement(mc);
        if (awaitingStat && now >= nextStat) pollMine(mc, now);
        long age = now - start;

        int phase = Math.min(lastCompletedSwitch(), MAX_PHASES - 1);
        boolean selected = (phase % 2 == 0) == first;
        if (has("pending-" + (phase + 1))) {
            if (selected && !shown && PlanC.isHidden()) stamp("hidden-" + (phase + 1), role());
            if (!selected && shown && !PlanC.isHidden() && has("hidden-" + (phase + 1))
                    && mc.gameRenderer.mainCamera().entity() == mc.player) {
                verifyView(mc);
                stamp("shown-" + (phase + 1), role() + " elapsedMs=" + age / 1_000_000L
                        + " ownPlayer=" + playerId + " window=shown");
                log("SWITCH #" + (phase + 1) + " with own visible stock HUD/camera");
            }
        }
        if (age >= (targeted ? 110 * SECOND : DURATION) && phase >= (targeted ? 8 : 12)) {
            report(mc, age);
            return;
        }
        if (!shown || !selected || !PlanC.hasFocus()) return;
        if (mc.gui.screen() instanceof PauseScreen) mc.gui.setScreen(null);
        if (has("pending-" + (phase + 1))) {
            if (mc.gui.screen() instanceof SwitchScreen) {
                press(mc, InputConstants.KEY_F6);
                press(mc, InputConstants.KEY_RETURN);
            }
            return;
        }
        if (phase != lastPhase) {
            check(mc.gui.screen() == null, "Unexpected screen during takeover");
            verifyView(mc);
            lastPhase = phase;
            switchStage = 0;
            phaseCount++;
            backwards = phaseCount % 2 == 0;
            waypoints.clear();
            controlTicks = contiguousTicks = 0;
            phaseStart = 0;
            phaseDistance = 0;
            holdDone = false;
            takeoff = mc.player.getY();
            riseAt = mc.player.position();
            press(mc, InputConstants.KEY_E);
            if (!(mc.gui.screen() instanceof InventoryScreen)) KeyMapping.click(mc.options.keyInventory.getDefaultKey());
            return;
        }
        if (switchStage == 0) {
            if (mc.gui.screen() instanceof InventoryScreen inv && inv.getMenu() == mc.player.inventoryMenu) {
                checks++;
                inv.onClose();
                switchStage = 1;
                if (targeted && first) {
                    // C1 is purely a switch partner; it already mined a natural block
                    // in the main test, so don't drive it or disturb a second block.
                    holdDone = true;
                    phaseStart = now;
                }
            } else {
                check(++controlTicks < 30, "E did not open own stock inventory");
            }
            return;
        }
        if (mc.gui.screen() != null) return; // Never drive through another screen.
        if (!holdDone) {
            drive(mc, now);
            return;
        }
        if (!(targeted && first) && !mined && !awaitingStat && now < phaseStart + HOLD + 3 * SECOND) {
            attemptMine(mc, now);
            return;
        }
        if (digging) {
            mc.gameMode.stopDestroyBlock();
            digging = false;
            // Keep the same natural candidate. Never mine a second block if a late
            // prediction/confirmation is still outstanding or the location is protected.
        }
        mc.player.setXRot(0f);
        if (phase + 1 >= MAX_PHASES) return;
        release(mc);
        stamp("pending-" + (phase + 1), role() + " elapsedMs=" + age / 1_000_000L);
        press(mc, phase % 2 == 0 ? InputConstants.KEY_Z : InputConstants.KEY_F6);
    }

    private void verifyView(Minecraft mc) {
        check(mc.gameRenderer.mainCamera().entity() == mc.player, "Rendered camera did not follow this visible JVM");
        check(mc.getCameraEntity() == mc.player && mc.player == originalPlayer, "Incorrect HUD camera/player");
        check(mc.player.getInventory().getSelectedSlot() >= 0 && mc.player.getInventory().getSelectedSlot() <= 8,
                "Invalid stock hotbar selection");
        check(mc.player.getHealth() > 0 && mc.player.getHealth() <= mc.player.getMaxHealth(),
                "Incorrect HUD health state");
        checks++;
    }

    private void drive(Minecraft mc, long now) {
        if (phaseStart == 0) {
            phaseStart = now;
            phaseOrigin = mc.player.position();
            lastPosition = phaseOrigin;
            log("HOLD start: " + (backwards ? "S" : "W") + ", uninterrupted 15 seconds");
        }
        if (now - phaseStart >= HOLD) {
            release(mc);
            holdDone = true;
            minContiguous = Math.min(minContiguous, contiguousTicks);
            if (backwards) { backPhases++; maxBackward = Math.max(maxBackward, phaseDistance); }
            else { forwardPhases++; maxForward = Math.max(maxForward, phaseDistance); }
            log("HOLD complete " + (backwards ? "S" : "W") + " durationMs=" + (now - phaseStart) / 1_000_000L
                    + " sampledConsecutiveTicks=" + contiguousTicks + " walked=" + rounded(phaseDistance)
                    + " displacement=" + rounded(flatDistance(phaseOrigin, mc.player.position())));
            return;
        }
        // Preserve one held button at every gameplay tick. No press/release taps or motion packets.
        mc.options.keyUp.setDown(!backwards);
        mc.options.keyDown.setDown(backwards);
        contiguousTicks++;
        if ((contiguousTicks % 6) == 1) {
            float preferred = baselineYaw + ((phaseCount / 3) % 2 == 0 ? 0f : 55f);
            if (!(targeted && !first && seekNewGround(mc, preferred, backwards)))
                chooseHeading(mc, preferred, backwards);
        }
        if (mc.player.onGround() && jumpTimer == 0
                && (contiguousTicks == 25 || needsStep(mc, backwards))) {
            jumpTimer = 5;
            takeoff = mc.player.getY();
            riseAt = mc.player.position();
        }
        mc.options.keyJump.setDown(jumpTimer > 0);
        if (jumpTimer > 0) jumpTimer--;
        if (riseAt != null && flatDistance(riseAt, mc.player.position()) < 3.5)
            actualJump = Math.max(actualJump, mc.player.getY() - takeoff);
    }

    private void trackedMovement(Minecraft mc) {
        Vec3 p = mc.player.position();
        String chunk = mc.player.chunkPosition().toString();
        visitedChunks.add(chunk);
        if (mc.level.hasChunk(mc.player.chunkPosition().x(), mc.player.chunkPosition().z()))
            occupiedLoadedChunks.add(chunk);
        double step = flatDistance(lastPosition, p);
        if (step < 2.0) {
            trajectory += step;
            if (phaseStart > 0 && !holdDone && lastShown) {
                phaseDistance += step;
                (backwards ? backwardChunks : forwardChunks).add(chunk);
            }
        }
        lastPosition = p;
        long key = BlockPos.asLong(mc.player.blockPosition().getX(), 0, mc.player.blockPosition().getZ());
        if (key != lastCell) {
            cellsVisited.merge(key, 1, Integer::sum);
            lastCell = key;
        }
        furthest = Math.max(furthest, flatDistance(origin, p));
        // Vanilla's cache exposes changes populated from the received chunk stream.
        var iter = mc.level.getChunkSource().addedLoadedChunks().iterator();
        while (iter.hasNext()) receivedChunks.add(Long.toString(iter.nextLong()));
    }

    /**
     * Select a short walkable route through currently loaded chunks. This steers
     * the view only; the one held vanilla movement key still does all movement.
     */
    private boolean seekNewGround(Minecraft mc, float preferred, boolean reverse) {
        var player = mc.player;
        if (!player.onGround() && waypoints.isEmpty()) return false;
        Vec3 pos = player.position();
        while (!waypoints.isEmpty()) {
            BlockPos next = waypoints.peekFirst();
            if (Math.hypot(next.getX() + .5 - pos.x, next.getZ() + .5 - pos.z) > .62) break;
            waypoints.removeFirst();
        }
        if (waypoints.isEmpty() || player.horizontalCollision && contiguousTicks % 18 == 1) {
            waypoints.clear();
            var start = player.blockPosition().immutable();
            var parents = new HashMap<BlockPos, BlockPos>();
            var q = new ArrayDeque<BlockPos>();
            parents.put(start, start);
            q.add(start);
            BlockPos best = start;
            double maxScore = -Double.MAX_VALUE;
            double ideal = Math.toRadians(preferred + (reverse ? 180 : 0));
            while (!q.isEmpty() && parents.size() < 280) {
                var cur = q.removeFirst();
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos projected = cur.relative(dir);
                    if (Math.abs(projected.getX() - start.getX()) > 11
                            || Math.abs(projected.getZ() - start.getZ()) > 11
                            || !mc.level.hasChunkAt(projected)) continue;
                    int surface = standY(mc, projected);
                    if (surface == Integer.MIN_VALUE) continue;
                    var next = new BlockPos(projected.getX(), surface, projected.getZ());
                    if (surface > cur.getY() && !clear(mc, cur.above(2))) continue;
                    if (parents.putIfAbsent(next, cur) != null) continue;
                    q.add(next);
                    double dx = next.getX() + .5 - pos.x, dz = next.getZ() + .5 - pos.z;
                    double length = Math.hypot(dx, dz);
                    if (length < 1.4) continue;
                    double alongHeading = -Math.sin(ideal) * dx + Math.cos(ideal) * dz;
                    double explore = Math.hypot(next.getX() + .5 - origin.x, next.getZ() + .5 - origin.z);
                    double visits = cellsVisited.getOrDefault(BlockPos.asLong(next.getX(), 0, next.getZ()), 0);
                    double score = length * .6 + alongHeading * .30 + explore * .48 - Math.min(visits, 9) * 1.9;
                    if (score > maxScore) { maxScore = score; best = next; }
                }
            }
            for (BlockPos n = best; !n.equals(start); n = parents.get(n)) waypoints.addFirst(n);
        }
        if (waypoints.isEmpty()) return false;
        BlockPos next = waypoints.peekFirst();
        float heading = (float)Math.toDegrees(Math.atan2(pos.x - next.getX() - .5, next.getZ() + .5 - pos.z));
        mc.player.setYRot(heading - (reverse ? 180f : 0f));
        mc.player.setXRot(0f);
        if (next.getY() > player.blockPosition().getY() && player.onGround() && jumpTimer == 0) jumpTimer = 5;
        return true;
    }

    private void chooseHeading(Minecraft mc, float yaw, boolean reverse) {
        float current = mc.player.getYRot();
        float best = yaw;
        double score = -Double.MAX_VALUE;
        for (int delta : new int[]{0, 20, -20, 45, -45, 75, -75, 105, -105, 140, -140, 180}) {
            float heading = yaw + delta;
            double s = safeDistance(mc, heading + (reverse ? 180 : 0)) * 2
                    - Math.abs(delta) / 65.0
                    - Math.abs(net.minecraft.util.Mth.wrapDegrees(heading - current)) / 120.0;
            if (s > score) { score = s; best = heading; }
        }
        mc.player.setYRot(best);
        mc.player.setXRot(0f);
    }

    private double safeDistance(Minecraft mc, float bearing) {
        double r = Math.toRadians(bearing);
        Vec3 here = mc.player.position();
        int y = mc.player.blockPosition().getY();
        for (int n = 1; n < 14; n++) {
            double range = n * .65;
            BlockPos p = BlockPos.containing(here.x - Math.sin(r) * range, y,
                    here.z + Math.cos(r) * range);
            int next = standY(mc, p);
            if (next == Integer.MIN_VALUE || !mc.level.hasChunkAt(p)) return range - .65;
            y = next;
        }
        return 9;
    }

    private int standY(Minecraft mc, BlockPos p) {
        for (int dy : new int[]{0, 1, -1, -2}) {
            var q = p.offset(0, dy, 0);
            var floor = mc.level.getBlockState(q.below());
            if (floor.is(Blocks.MAGMA_BLOCK) || floor.is(Blocks.CAMPFIRE) || floor.is(Blocks.SOUL_CAMPFIRE)
                    || floor.is(Blocks.CACTUS) || floor.is(Blocks.POWDER_SNOW)) continue;
            if (!floor.isAir() && !floor.getCollisionShape(mc.level, q.below()).isEmpty()
                    && floor.getFluidState().isEmpty()
                    && clear(mc, q) && clear(mc, q.above())) return q.getY();
        }
        return Integer.MIN_VALUE;
    }

    private static boolean clear(Minecraft mc, BlockPos p) {
        var state = mc.level.getBlockState(p);
        return state.getFluidState().isEmpty()
                && (state.getCollisionShape(mc.level, p).isEmpty()
                || state.is(Blocks.SNOW) && state.getValue(SnowLayerBlock.LAYERS) <= 2);
    }

    private boolean needsStep(Minecraft mc, boolean reverse) {
        var p = mc.player.position();
        double r = Math.toRadians(mc.player.getYRot() + (reverse ? 180 : 0));
        var q = BlockPos.containing(p.x - Math.sin(r) * .95, p.y, p.z + Math.cos(r) * .95);
        return standY(mc, q) == mc.player.blockPosition().getY() + 1;
    }

    private void attemptMine(Minecraft mc, long now) {
        if (target != null && mc.level.hasChunkAt(target) && mc.level.getBlockState(target).isAir()) {
            digging = false;
            awaitingStat = true;
            nextStat = now;
            return;
        }
        if (furthest < 26 || flatDistance(origin, mc.player.position()) < 22 || !mc.player.onGround()) return;
        mc.player.setXRot(89.5f);
        if (target == null) {
            if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;
            BlockPos pos = hit.getBlockPos();
            BlockState state = mc.level.getBlockState(pos);
            if (!NATURAL_LOOSE.contains(state.getBlock()) || !looksUndeveloped(mc, pos)) return;
            target = pos.immutable();
            targetType = state.getBlock();
            beforeMined = mc.player.getStats().getValue(Stats.BLOCK_MINED, targetType);
            currentMiningTick = 0;
            mc.getConnection().send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
            minedEvidence = "attempted " + material(targetType);
            return;
        }
        if (!digging && ++currentMiningTick < 8) {
            beforeMined = mc.player.getStats().getValue(Stats.BLOCK_MINED, targetType);
            return;
        }
        if (!(mc.hitResult instanceof BlockHitResult hit) || !hit.getBlockPos().equals(target)
                || !mc.level.getBlockState(target).is(targetType)) return;
        if (!digging) {
            digging = mc.gameMode.startDestroyBlock(target, hit.getDirection());
        } else {
            mc.gameMode.continueDestroyBlock(target, hit.getDirection());
        }
    }

    private void pollMine(Minecraft mc, long now) {
        int count = mc.player.getStats().getValue(Stats.BLOCK_MINED, targetType);
        if (count > beforeMined && mc.level.getBlockState(target).isAir()) {
            mined = true;
            awaitingStat = false;
            minedEvidence = material(targetType) + " pos=" + target.toShortString()
                    + " serverActorStat=" + beforeMined + "->" + count;
            log("BREAK confirmed by own server-returned mining stat and air block: " + minedEvidence);
        } else {
            mc.getConnection().send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
            nextStat = now + 2 * SECOND;
        }
    }

    private boolean looksUndeveloped(Minecraft mc, BlockPos pos) {
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-5, -2, -5), pos.offset(5, 3, 5))) {
            if (!mc.level.hasChunkAt(p)) return false;
            var st = mc.level.getBlockState(p);
            if (st.hasBlockEntity()) return false;
            String id = material(st.getBlock());
            if (id.matches(".*(planks|stone_brick|cobblestone_wall|torch|fence|lantern|glass|rail|carpet|concrete|stairs|slab|terracotta|redstone|pressure_plate|button|_wool).*"))
                return false;
        }
        return true;
    }

    private int lastCompletedSwitch() {
        int i = 0;
        while (i < MAX_PHASES && has("shown-" + (i + 1))) i++;
        return i;
    }

    private void report(Minecraft mc, long age) throws IOException {
        release(mc);
        String row = (targeted ? first ? "SWITCH SUPPORT " : "TARGETED RETEST " : "") + name() + " peer=" + (first ? B : A) + " monotonicSeconds=" + rounded(age / (double) SECOND)
                + " switchAcks=" + lastCompletedSwitch() + " visibleStockGuiChecks=" + checks
                + " ownPlayerTicks=" + (mc.player.tickCount - tickStart) + " connectionUnchanged=true"
                + " heldWPhases=" + forwardPhases + " heldSPhases=" + backPhases + " minHeldTicks=" + (forwardPhases + backPhases == 0 ? 0 : minContiguous)
                + " maxWTravel=" + rounded(maxForward) + " maxSTravel=" + rounded(maxBackward)
                + " totalTravel=" + rounded(trajectory) + " maxAwayFromSpawnPoint=" + rounded(furthest)
                + " loadedOccupiedChunks=" + occupiedLoadedChunks.size() + " ownChunks=" + visitedChunks.size()
                + " packetAddedChunks=" + receivedChunks.size() + " wChunks=" + forwardChunks.size()
                + " sChunks=" + backwardChunks.size() + " jumpRise=" + rounded(actualJump)
                + " block=" + minedEvidence + " blockActorEvidence=" + mined;
        boolean passed = targeted && first ? checks >= 7 && mc.player.tickCount - tickStart >= 1200
                : forwardPhases >= 2 && backPhases >= 2 && minContiguous >= 150 && maxForward > 16 && maxBackward > 16
                && occupiedLoadedChunks.size() >= 3 && forwardChunks.size() >= 2 && backwardChunks.size() >= 2
                && checks >= 10 && mc.player.tickCount - tickStart >= (targeted ? 1600 : 3500)
                && actualJump > .65 && mined;
        stamp("result-" + role(), (passed ? "PASS " : "PARTIAL ") + row);
        log((passed ? "PASS " : "PARTIAL ") + row);
        finished = true;
    }

    private static double flatDistance(Vec3 a, Vec3 b) { return a.subtract(b).horizontalDistance(); }
    private static String rounded(double d) { return String.format(Locale.ROOT, "%.3f", d); }
    private static String material(Block b) { return BuiltInRegistries.BLOCK.getKey(b).toString(); }
    private void log(String s) { System.out.println("[C-EXISTING " + role() + "] " + s); }
    private String role() { return first ? "A" : "B"; }
    private String opposite() { return first ? "B" : "A"; }
    private String name() { return first ? A : B; }
    private boolean has(String name) { return Files.isRegularFile(root.resolve(name)); }
    private String read(String name) throws IOException { return Files.readString(root.resolve(name)).trim(); }
    private void stamp(String name, String value) throws IOException {
        if (has(name)) return;
        var temp = Files.createTempFile(root, ".external-soak-", ".tmp");
        Files.writeString(temp, value);
        Files.move(temp, root.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    }
    private static void check(boolean b, String msg) { if (!b) throw new IllegalStateException(msg); }
    private static void release(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyJump.setDown(false);
    }
    private static void press(Minecraft mc, int code) {
        mc.keyboardHandler.keyPress(mc.getWindow().handle(), InputConstants.PRESS, new KeyEvent(code, 0, 0));
    }
}
