package io.schism.planc;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Launch two disposable, offline-test Fabric game profiles, each in a fresh JVM. */
public final class PairLauncher {
    public static void main(String[] args) throws Exception {
        String cp = Files.readString(Path.of(args[0])).replace('\\', '/');
        boolean externalHost = args.length == 4;
        Path root = externalHost ? Path.of(args[3]).toRealPath()
                : Files.createTempDirectory(Files.createDirectories(Path.of(args[1])), "pair-");
        boolean existing = externalHost && root.getFileName().toString().matches("pair-existing-[A-Za-z0-9_-]+");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<Process> clients = new ArrayList<>();
        System.out.println("TEST DIRECTORY: " + root);
        try {
            if (externalHost) {
                if ((!existing && !root.getFileName().toString().matches("pair-loom-[A-Za-z0-9_-]+"))
                        || !root.getParent().equals(Path.of(args[1]).toRealPath()))
                    throw new IllegalArgumentException("External host must use a clean local Loom test directory");
                long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
                while (!Files.exists(root.resolve(existing ? "A/existing-ready" : "A/spawned"))) {
                    if (System.nanoTime() > limit || Files.exists(root.resolve(existing ? "failure-A" : "failure")))
                        throw new IllegalStateException(existing ? "First isolated client did not join requested server" :
                                "Loom host did not create test world");
                    Thread.sleep(350);
                }
            }
            for (String role : externalHost ? List.of("B") : List.of("A", "B")) {
                Path dir = Files.createDirectory(root.resolve(role));
                Files.writeString(dir.resolve("options.txt"),
                        "version:5023\nonboardAccessibility:false\npauseOnLostFocus:false\ntutorialStep:none\nrenderDistance:3\nsimulationDistance:5\n"
                        + "maxFps:30\nenableVsync:false\nsoundCategory_master:0.0\n");
                // Long classpaths exceed the CreateProcess limit on Windows.
                Files.writeString(dir.resolve("launch.args"), "-classpath\n\"" + cp + "\"\n", StandardCharsets.UTF_8);
                var temp = Files.createDirectory(dir.resolve("tmp"));
                var config = dir.resolve("fabric-launch.cfg");
                Files.writeString(config, "commonProperties\n\tfabric.development=true\n"
                        + "\tfabric.defaultModDistributionNamespace=official\n\tfabric.defaultMixinRemapType=static\n"
                        + "\tlog4j2.formatMsgNoLookups=true\n");
                var pb = new ProcessBuilder(java, "-Xms256m", "-Xmx1792m", "-XX:ActiveProcessorCount=4",
                        "--enable-native-access=ALL-UNNAMED",
                        "-XX:ErrorFile=" + dir.resolve("hs_err_pid%p.log"),
                        "-Djava.io.tmpdir=" + temp, "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + temp,
                        "-Dfabric.dli.config=" + config, "-Dfabric.dli.env=client",
                        "-Dfabric.dli.main=net.fabricmc.loader.impl.launch.knot.KnotClient",
                        "-Duser.home=" + root, (existing ? "-Dschism.existing=" : "-Dschism.test=") + root, "-Dschism.group=pair",
                        "@launch.args", "net.fabricmc.devlaunchinjector.Main",
                        "--version", "26.3", "--assetIndex", "26.3-34", "--assetsDir", args[2],
                        "--gameDir", dir.toString(), "--accessToken", "0", "--username", existing ? "SchismC2" : ("SchismTest" + role),
                        "--width", existing ? "640" : "800", "--height", existing ? "360" : "450", "--offlineDeveloperMode");
                // Keep native libraries and launcher caches scoped to this disposable profile.
                pb.environment().put("TMP", temp.toString());
                pb.environment().put("TEMP", temp.toString());
                // Optional null driver for environments with no physical sound device.
                if ("1".equals(System.getenv("SCHISM_TEST_NULL_AUDIO")))
                    pb.environment().put("ALSOFT_DRIVERS", "null");
                if ("1".equals(System.getenv("SCHISM_TEST_C1"))) {
                    pb.command().add(1, "-XX:TieredStopAtLevel=1");
                }
                if (existing && "1".equals(System.getenv("SCHISM_EXISTING_TARGETED"))) {
                    pb.command().add(1, "-Dschism.existingTargeted=true");
                }
                String backend = System.getenv("SCHISM_TEST_BACKEND");
                if ("vulkan".equals(backend) || "opengl".equals(backend)) {
                    pb.command().addAll(List.of("--graphicsBackend", backend));
                }
                pb.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(dir.resolve("console.log").toFile());
                var p = pb.start();
                System.out.println("Process " + role + ": " + p.pid());
                clients.add(p);
                if ("A".equals(role)) {
                    long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
                    while (!Files.exists(dir.resolve("spawned"))) {
                        if (p.waitFor(350, TimeUnit.MILLISECONDS))
                            throw new IllegalStateException("First client exited with " + p.exitValue());
                        if (System.nanoTime() > timeout)
                            throw new IllegalStateException("First client did not reach its world in time");
                    }
                }
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(existing ? 490 : 330);
            while (clients.stream().anyMatch(Process::isAlive)) {
                for (var p : clients) {
                    if (!p.isAlive() && p.exitValue() != 0)
                        throw new IllegalStateException("PID " + p.pid() + " exited with " + p.exitValue());
                }
                if (System.nanoTime() > deadline) throw new IllegalStateException("Game test timed out");
                Thread.sleep(500);
            }
            if (existing) {
                boolean bothPassed = true;
                for (String role : List.of("A", "B")) {
                    Path report = root.resolve("result-" + role);
                    if (!Files.isRegularFile(report)) {
                        Path failure = root.resolve("failure-" + role);
                        throw new IllegalStateException(role + (Files.isRegularFile(failure)
                                ? ": " + Files.readString(failure) : " closed before result"));
                    }
                    String line = Files.readString(report);
                    bothPassed &= line.startsWith("PASS ");
                    System.out.println(line);
                }
                if (!bothPassed) throw new IllegalStateException("At least one fixture criterion is partial");
                System.out.println("1".equals(System.getenv("SCHISM_EXISTING_TARGETED"))
                        ? "PASS: supplemental C2 route validation (C1 switched only)"
                        : "PASS: two isolated JVMs on requested localhost, five minute hold/movement/GUI/terrain test");
                return;
            }
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (externalHost && !Files.isRegularFile(root.resolve("A/result.txt")) && System.nanoTime() < limit)
                Thread.sleep(200);
            for (String role : List.of("A", "B")) {
                Path report = root.resolve(role).resolve("result.txt");
                System.out.println(role + ": " + Files.readString(report));
            }
            System.out.println("Server: " + Files.readString(root.resolve("server-result")));
            if (clients.stream().anyMatch(p -> p.exitValue() != 0)) throw new IllegalStateException("Nonzero exit");
            System.out.println("PASS: independent Fabric JVMs sharing a natural loopback world for 120+ s");
        } finally {
            Files.writeString(root.resolve("stop"), "");
            for (Process p : clients) {
                if (p.isAlive() && !p.waitFor(15, TimeUnit.SECONDS)) {
                    p.destroy();
                    if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
                }
            }
        }
    }
}
