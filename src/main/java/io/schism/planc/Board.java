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
    private static final int SLOTS = 8, ROW = 40, SIZE = 8 + SLOTS * ROW;
    private static final int VERSION = 0x53435031; // SCP1
    private static final int MUTEX = 4096;
    private final FileChannel file;
    private final byte[] profile;
    private FileLock lease;
    private int slot = -1;

    public record View(int slot, int online, boolean selected) {}

    public static Board join(String group, Path gameDir) throws IOException {
        if (!group.matches("[A-Za-z0-9_-]{1,32}")) throw new IOException("Invalid schism.group");
        Path home = Path.of(System.getProperty("user.home")).toRealPath();
        if (home.toString().startsWith("\\\\")) throw new IOException("Use a local home directory");
        Path name = home.resolve(".schism-c-" + group + ".v1");
        return new Board(name, gameDir.toRealPath());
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
    public Optional<View> poll(boolean cycle) throws IOException {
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
                state.putInt(0, VERSION).putInt(4, -1);
            }
            long now = System.currentTimeMillis();
            int active = state.getInt(4);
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
                int row = 8 + i * ROW;
                if (slot < 0 && Arrays.equals(profile, 0, 32, state.array(), row + 8, row + ROW))
                    throw new IOException("Each game process needs a distinct game directory");
                long elapsed = now - state.getLong(row);
                // A suspended process cannot strand every window. When it wakes it
                // will observe the new owner before participating again.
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
            }
            live[slot] = true;
            count++;
            int row = 8 + slot * ROW;
            state.putLong(row, now).put(row + 8, profile);
            if (active < 0 || active >= SLOTS || !live[active]) active = slot;
            if (cycle && active == slot) {
                for (int k = 1; k < SLOTS; k++) {
                    int next = (slot + k) % SLOTS;
                    if (live[next]) {
                        active = next;
                        break;
                    }
                }
            }
            state.putInt(4, active).rewind();
            while (state.hasRemaining()) {
                if (file.write(state, state.position()) <= 0) throw new IOException("Short board write");
            }
            return Optional.of(new View(slot, count, active == slot));
        }
    }

    @Override public void close() throws IOException {
        // Closing the channel releases all locks, including the slot lease.
        file.close();
    }
}
