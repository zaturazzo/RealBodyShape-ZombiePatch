package rbs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * ~/Zomboid/Lua/RealBodyShape_agent.txt: written while the patch is live, deleted when the JVM exits (read by the mod's
 * Lua). In the user folder the game runs with, which a player can move (-cachedir, {@link ModFiles#zomboid}).
 */
final class Marker {
    static final String FILE = "RealBodyShape_agent.txt";
    private static boolean hooked;
    /** the patch folder was made again in this run: the player has to start the game once more to use it (PatchUpdate) */
    static volatile boolean restart;
    /** where this run's marker is */
    private static Path written;

    private Marker() {}

    static Path path() {
        return ModFiles.zomboid().resolve("Lua").resolve(FILE);
    }

    static void write(boolean patched, String mode, String note) {
        write(path(), patched, mode, note);
    }

    /**
     * before the game runs (the javaagent): in the usual folder, without asking the game - that would load one of its
     * classes too early to be patched. The next {@link #write} moves it to the folder the game runs with.
     */
    static void early(String mode, String note) {
        write(ModFiles.homeZomboid().resolve("Lua").resolve(FILE), false, mode, note);
    }

    private static synchronized void write(Path p, boolean patched, String mode, String note) {
        try {
            Files.createDirectories(p.getParent());
            if (written != null && !written.equals(p)) Files.deleteIfExists(written);
            written = p;
            String text = "version=" + RBSAgent.VERSION + "\npatched=" + (patched ? 1 : 0) + "\nmode=" + mode
                    + "\nfiles=" + (patched && putsFiles() ? 1 : 0) + "\nrestart=" + (restart ? 1 : 0)
                    + "\ntime=" + System.currentTimeMillis() + "\nnote=" + (note == null ? "" : note) + "\n";
            Files.write(p, text.getBytes(StandardCharsets.UTF_8));
            if (!hooked) {
                hooked = true;
                Runtime.getRuntime().addShutdownHook(new Thread(Marker::delete, "rbs-marker"));
            }
        } catch (Exception e) {
            System.out.println("[RBS] marker file: " + e);
        }
    }

    /**
     * the game running now (42.23+) has our hook in its mod storage, so the model files our Lua builds land where the game
     * loads them (StorageHook). Asked of the class in use: right after an update the old patch folder still runs, without
     * it. (The ZombieBuddy build needs no such line: the Lua goes by its version.)
     */
    private static boolean putsFiles() {
        try {
            Class<?> c = Class.forName("zombie.Lua.ModStorage", false, Marker.class.getClassLoader());
            c.getMethod(RBSAgent.RENAMED_STORAGE_WRITER, String.class);
            return true;
        } catch (Throwable t) {
            return false;                                      // an older game, or not patched (yet)
        }
    }

    static synchronized void delete() {
        try {
            if (written != null) Files.deleteIfExists(written);
        } catch (Exception ignored) {}
    }
}
