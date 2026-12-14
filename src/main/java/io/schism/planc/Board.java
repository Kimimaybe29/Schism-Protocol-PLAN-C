package io.schism.planc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static java.nio.file.StandardOpenOption.*;

/**
 * Local IPC with the OS user as the trust boundary. No listening socket, credentials,
 * commands, or world data. A kernel byte-range lease per process dies with the JVM.
 * A separate transaction lock serializes elections; never wait for it on the game thread.
 */
public final class Board implements AutoCloseable {
    private static final int SLOTS = 8, HEADER = 12, ROW = 56, SIZE = HEADER + SLOTS * ROW;
    private static final int VERSION = 0x53435032; // SCP2
    private static final int MUTEX = 4096;
    private final FileChannel file;
    private final byte[] profile;
    private byte[] label = new byte[16];
    private FileLock lease;
    private int slot = -1;

    public static final int STAY = -1, NEXT = -2;
    public record Peer(int slot, String label) {}
    public record View(int slot, int online, boolean selected, List<Peer> peers) {}

    public static Board join(String group, Path gameDir, String label) throws IOException {
        if (!group.matches("[A-Za-z0-9_-]{1,32}")) throw new IOException("Invalid schism.group");
        Path home = Path.of(System.getProperty("user.home")).toRealPath();
        if (home.toString().startsWith("\\\\")) throw new IOException("Use a local home directory");
        Path name = home.resolve(".schism-c-" + group + ".v2");
        Board board = new Board(name, gameDir.toRealPath());
        String safe = label.replaceAll("[^a-zA-Z0-9_]", "_");
        board.label = Arrays.copyOf(safe.getBytes(StandardCharsets.US_ASCII), 16);
        return board;
    }

    Board(Path name, Path realPath) throws IOException {
        try {
            profile = MessageDigest.getInstance("SHA-256").digest(
                    realPath.toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        UserPrincipal owner = Files.getOwner(name.getParent());
        FileAttribute<?> permissions;
        if (name.getFileSystem().supportedFileAttributeViews().contains("acl")) {
            var acl = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
            permissions = new FileAttribute<List<AclEntry>>() {
                public String name() { return "acl:acl"; }
                public List<AclEntry> value() { return List.of(acl); }
            };
        } else {
            permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        }
        file = FileChannel.open(name, Set.of(READ, WRITE, CREATE, LinkOption.NOFOLLOW_LINKS), permissions);
        if (!Files.getOwner(name, LinkOption.NOFOLLOW_LINKS).equals(owner)) {
            file.close();
            throw new IOException("Board does not belong to profile owner");
        }
    }

    /** Empty means a peer currently owns the transaction lock; retry next tick. */
    public Optional<View> poll(int request, boolean hidden) throws IOException {
        try (FileLock tx = file.tryLock(MUTEX, 1, false)) {
            if (tx == null) return Optional.empty();
            ByteBuffer state = ByteBuffer.allocate(SIZE);
            if (file.size() != 0) {
                if (file.size() != SIZE) throw new IOException("Invalid board size");
                while (state.hasRemaining()) {
                    if (file.read(state, state.position()) <= 0) throw new IOException("Short board");
                }
                if (state.getInt(0) != VERSION) throw new IOException("Incompatible board");
            } else {
                state.putInt(0, VERSION).putInt(4, -1).putInt(8, -1);
            }
            long now = System.currentTimeMillis();
            int active = state.getInt(4);
            int presented = state.getInt(8);
            boolean[] held = new boolean[SLOTS];
            int available = -1;
            boolean[] live = new boolean[SLOTS];
            int count = 0;
            for (int i = 0; i < SLOTS; i++) {
                if (i == slot) continue;
                try (FileLock probe = file.tryLock(MUTEX + 1 + i, 1, false)) {
                    if (probe != null) {
                        if (available < 0) available = i;
                        continue;
                    }
                }
                held[i] = true;
                int row = HEADER + i * ROW;
                if (slot < 0 && Arrays.equals(profile, 0, 32, state.array(), row + 8, row + 40))
                    throw new IOException("Each game process needs a distinct game directory");
                long elapsed = now - state.getLong(row);
                // A stale peer is not selectable, but can still own a visible window.
                // Never show a second window until it hides or its process exits.
                if (elapsed >= 0 && elapsed < 5000) {
                    live[i] = true;
                    count++;
                }
            }
            if (slot < 0) {
                if (available < 0) throw new IOException("Group is full (8 clients)");
                lease = file.tryLock(MUTEX + 1 + available, 1, false);
                if (lease == null) return Optional.empty();
                slot = available;
                if (active == slot) active = -1;
                if (presented == slot) presented = -1;
            }
            live[slot] = true;
            count++;
            held[slot] = true;
            int row = HEADER + slot * ROW;
            state.putLong(row, now).put(row + 8, profile).put(row + 40, label);
            if (presented >= 0 && (presented >= SLOTS || !held[presented])) presented = -1;
            if (hidden && presented == slot && active != slot) presented = -1;
            if (active < 0 || active >= SLOTS || !live[active]) active = presented >= 0 ? presented : slot;
            if (request == NEXT && active == slot) {
                for (int k = 1; k < SLOTS; k++) {
                    int next = (slot + k) % SLOTS;
                    if (live[next]) {
                        active = next;
                        break;
                    }
                }
            }
            if (request >= 0 && request < SLOTS && active == slot && live[request]) active = request;
            boolean chosen = active == slot && (presented == -1 || presented == slot);
            if (chosen) presented = slot; // Reserve before asking the client to show.
            state.putInt(4, active).putInt(8, presented).rewind();
            while (state.hasRemaining()) {
                if (file.write(state, state.position()) <= 0) throw new IOException("Short board write");
            }
            List<Peer> peers = new ArrayList<>();
            for (int i = 0; i < SLOTS; i++) if (live[i]) {
                int start = HEADER + i * ROW + 40;
                String name = new String(state.array(), start, 16, StandardCharsets.US_ASCII).trim();
                peers.add(new Peer(i, name.isEmpty() ? "Instance " + (i + 1) : name));
            }
            return Optional.of(new View(slot, count, chosen, List.copyOf(peers)));
        }
    }

    @Override public void close() throws IOException {
        // Closing the channel releases all locks, including the slot lease.
        file.close();
    }
}
