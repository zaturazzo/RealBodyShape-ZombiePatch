package rbs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** ~/Zomboid/Lua/RealBodyShape_agent.txt: written while the patch is live, deleted when the JVM exits (read by the mod's Lua). */
final class Marker {
    static final String FILE = "RealBodyShape_agent.txt";
    private static boolean hooked;
    /** the patch folder was made again in this run: the player has to start the game once more to use it (PatchUpdate) */
    static volatile boolean restart;

    private Marker() {}

    static Path path() {
        return Paths.get(System.getProperty("user.home"), "Zomboid", "Lua", FILE);
    }

    static synchronized void write(boolean patched, String mode, String note) {
        try {
            Path p = path();
            Files.createDirectories(p.getParent());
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

    static void delete() {
        try { Files.deleteIfExists(path()); } catch (Exception ignored) {}
    }
}
