package io.schism.planc;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** Independent-kernel-lock test; no game or external test framework required. */
public final class IpcTest {
    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            Path dir = Path.of(args[0]);
            try (Board second = new Board(dir.resolve("state"), dir.resolve("B"))) {
                check(!second.poll(false).orElseThrow().selected(), "newcomer stays hidden");
                check(!second.poll(true).orElseThrow().selected(), "hidden input cannot steal focus");
                System.out.println("ready");
                check(System.in.read() != -1, "parent has rotated");
                check(second.poll(false).orElseThrow().selected(), "second gained focus");
                System.out.println("active");
                System.in.read();
                Runtime.getRuntime().halt(0); // release a lease without close()
            }
            return;
        }
        Path dir = Files.createTempDirectory(Path.of("build"), "ipc-").toAbsolutePath();
        Path state = dir.resolve("state");
        try (Board first = new Board(state, dir.resolve("A"))) {
            check(first.poll(true).orElseThrow().selected(), "single process is visible");
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process other = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    IpcTest.class.getName(), dir.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                var input = other.inputReader();
                check("ready".equals(input.readLine()), "child initial state");
                var handoff = first.poll(true).orElseThrow();
                check(handoff.online() == 2 && !handoff.selected(), "hand off to peer");
                other.getOutputStream().write(1);
                other.getOutputStream().flush();
                check("active".equals(input.readLine()), "child now visible");
                other.getOutputStream().write(1);
                other.getOutputStream().flush();
                check(other.waitFor(15, TimeUnit.SECONDS) && other.exitValue() == 0, "abrupt exit");
                var fallback = first.poll(false).orElseThrow();
                check(fallback.selected() && fallback.online() == 1, "crash failover");
            } finally {
                if (other.isAlive()) other.destroyForcibly();
            }
        }
        System.out.println("PASS: separate JVMs, leader election, input isolation, rotation, crash failover");
    }
}
