package io.schism.planc;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Launch two disposable, offline-test Fabric game profiles, each in a fresh JVM. */
public final class PairLauncher {
    public static void main(String[] args) throws Exception {
        String cp = Files.readString(Path.of(args[0])).replace('\\', '/');
        Path root = Files.createTempDirectory(Files.createDirectories(Path.of(args[1])), "pair-");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<Process> clients = new ArrayList<>();
        System.out.println("TEST DIRECTORY: " + root);
        try {
            for (String role : List.of("A", "B")) {
                Path dir = Files.createDirectory(root.resolve(role));
                Files.writeString(dir.resolve("options.txt"),
                        "version:5023\nonboardAccessibility:false\ntutorialStep:none\nrenderDistance:3\nsimulationDistance:5\n"
                        + "maxFps:30\nenableVsync:false\nsoundCategory_master:0.0\n");
                // Long classpaths exceed the CreateProcess limit on Windows.
                Files.writeString(dir.resolve("launch.args"), "-classpath\n\"" + cp + "\"\n", StandardCharsets.UTF_8);
                var pb = new ProcessBuilder(java, "-Xms256m", "-Xmx1408m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=3",
                        "-Duser.home=" + root, "-Dschism.test=" + root, "-Dschism.group=pair",
                        "-Dfabric.development=true", "-Dfabric.defaultModDistributionNamespace=official",
                        "-Dfabric.defaultMixinRemapType=static", "-Dlog4j2.formatMsgNoLookups=true",
                        "@launch.args", "net.fabricmc.loader.impl.launch.knot.KnotClient",
                        "--version", "26.3", "--assetIndex", "26.3-34", "--assetsDir", args[2],
                        "--gameDir", dir.toString(), "--accessToken", "0", "--username", "SchismTest" + role,
                        "--width", "560", "--height", "315", "--disableMultiplayer", "--disableChat");
                // A disposable CI test should not claim a physical sound device.
                pb.environment().put("ALSOFT_DRIVERS", "null");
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
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(240);
            while (clients.stream().anyMatch(Process::isAlive)) {
                for (var p : clients) {
                    if (!p.isAlive() && p.exitValue() != 0)
                        throw new IllegalStateException("PID " + p.pid() + " exited with " + p.exitValue());
                }
                if (System.nanoTime() > deadline) throw new IllegalStateException("Game test timed out");
                Thread.sleep(500);
            }
            for (String role : List.of("A", "B")) {
                Path report = root.resolve(role).resolve("result.txt");
                System.out.println(role + ": " + Files.readString(report));
            }
            if (clients.stream().anyMatch(p -> p.exitValue() != 0)) throw new IllegalStateException("Nonzero exit");
            System.out.println("PASS: two production mod JVMs, F8 round trip, hidden fall, independent test worlds");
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
