package rbs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The game 42.23 changed where mods keep their files (♥Fate♥ on the Workshop page, 2026-12-03: "It will not update
 * mesh and give errors"; read from the 42.23.0-RC1 jar):
 * <ul>
 * <li>getModFileWriter is gone. Our Lua wrote every body and piece of clothes it builds with it, into the mod's own
 * common folder, the only place the game loads models from (mod storage is not searched for media). Now the Lua writes
 * them through its mod storage as {@code rbs_built/<mod id>/<path>}, and {@link #storageWriterEnter} sends them where
 * getModFileWriter put them. Only for one of our mods writing one of our mods' model files (.x / .fbx under
 * media/models_X), inside that mod's common folder; any other name goes to the game's storage as usual.</li>
 * <li>getFileWriter from a mod writes to ~/Zomboid/mod_storage/&lt;mod id&gt;/ instead of ~/Zomboid/Lua/ (reading falls
 * back to the old file): {@link #luaFile} finds our settings files in either place, the newest.</li>
 * </ul>
 * Nothing here runs on an older game: the hook's class (zombie.Lua.ModStorage) does not exist there, and the settings
 * stay in ~/Zomboid/Lua.
 */
public final class ModFiles {
    private ModFiles() {}

    static final String PREFIX = "rbs_built/";
    private static final Pattern OUR_MOD = Pattern.compile("(?i)RealBodyShape[A-Za-z0-9_]*");
    private static final ThreadLocal<Object> TAKEN = new ThreadLocal<>();

    private static volatile boolean failed, ready;
    private static Method getModDetails, getCommonDir;
    private static Constructor<?> fileWriter;
    private static Field storageRoot;
    private static int logs;

    /**
     * ModStorage.writer(name), before the game's: true when the name is one of our built model files and a writer into
     * the mod's folder was made (the game's is skipped, {@link #storageWriterTaken} hands ours over); false = as usual.
     */
    public static boolean storageWriterEnter(Object storage, String name) {
        TAKEN.remove();
        if (name == null || failed) return false;
        String n = name.replace('\\', '/');
        if (!n.startsWith(PREFIX)) return false;
        try {
            Object w = open(storage, n.substring(PREFIX.length()));
            if (w == null) return false;
            TAKEN.set(w);
            return true;
        } catch (Throwable t) {
            RBSHook.warn("mod files: " + name + " not written into the mod's folder: " + RBSHook.why(t));
            return false;
        }
    }

    /** ModStorage.writer(name), after: our writer when {@link #storageWriterEnter} made one, else null */
    public static Object storageWriterTaken() {
        Object w = TAKEN.get();
        TAKEN.remove();
        return w;
    }

    /** a writer into {@code <mod's common folder>/<path>} for "<mod id>/<path>", or null when it is not ours to write */
    static Object open(Object storage, String rest) throws Exception {
        int slash = rest.indexOf('/');
        if (slash <= 0) return null;
        String modId = rest.substring(0, slash), path = rest.substring(slash + 1);
        if (!allowed(modId, path)) {
            say("mod files: " + rest + " is not one of our model files - left to the game's storage");
            return null;
        }
        if (!ready) init();
        if (failed) return null;
        // the storage asked for is the calling mod's (the game decides it): only ours may write here
        Object root = storageRoot.get(storage);
        String own = root instanceof File ? ((File) root).getName().toLowerCase(Locale.ROOT) : "";
        if (!own.startsWith("realbodyshape")) {
            say("mod files: " + rest + " asked for by another mod's storage (" + own + ") - left to it");
            return null;
        }
        Object mod = getModDetails.invoke(null, modId);
        String common = mod == null ? null : (String) getCommonDir.invoke(mod);
        if (common == null || common.isEmpty()) {
            say("mod files: no folder for the mod " + modId + " (not on?) - " + path + " not written");
            return null;
        }
        File base = new File(common).getCanonicalFile();
        File f = new File(base, path).getCanonicalFile();
        if (!f.toPath().startsWith(base.toPath())) return null;            // (allowed() already keeps it inside)
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            say("mod files: cannot make the folder " + parent);
            return null;
        }
        PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8));
        say("mod files: the game's mod storage cannot hold models - " + path + " goes into " + modId + "'s folder, as before 42.23");
        return fileWriter.newInstance(pw);
    }

    /** one of our mods, one of the model files our Lua builds (media/models_X/... .x / .fbx), nothing that leaves it */
    static boolean allowed(String modId, String path) {
        if (modId == null || path == null || !OUR_MOD.matcher(modId).matches()) return false;
        String p = path.replace('\\', '/');
        String low = p.toLowerCase(Locale.ROOT);
        if (!low.startsWith("media/models_x/")) return false;
        if (!(low.endsWith(".x") || low.endsWith(".fbx"))) return false;
        if (p.contains("..") || p.contains(":") || p.startsWith("/") || p.contains("//")) return false;
        for (String part : p.split("/")) if (part.isEmpty() || part.trim().length() != part.length()) return false;
        return true;
    }

    // ---------------- our settings files ----------------

    private static volatile String[] storageDirs = new String[0];
    private static volatile long dirsNext;
    private static volatile Path dirsRoot;
    private static volatile Field cacheDir;

    /** ~/Zomboid: the game's user folder unless it was started with another */
    static Path homeZomboid() {
        return Paths.get(System.getProperty("user.home"), "Zomboid");
    }

    /**
     * The user folder the game runs with: ~/Zomboid, or the one it was started with (-cachedir=..., a folder of its own
     * for each version of the game). Ismaello, 2026-12-17: the marker went to ~/Zomboid/Lua while the game's Lua looked in
     * his own folder, so "the patch is not running" every time, and our settings files were not found here. Asked of
     * the game each time, not kept: it gets its folder only after it has started. The field first - getCacheDir() would
     * fix the usual folder when called before the game has read its options. Only for use once the game runs: it loads
     * the game's class (see {@link Marker#early}).
     */
    static Path zomboid() {
        try {
            Class<?> c = Class.forName("zombie.ZomboidFileSystem", false, ModFiles.class.getClassLoader());
            Object zfs = c.getField("instance").get(null);
            Object dir;
            try {
                Field f = cacheDir;
                if (f == null) {
                    f = c.getDeclaredField("cacheDir");
                    f.setAccessible(true);
                    cacheDir = f;
                }
                dir = f.get(zfs);
            } catch (NoSuchFieldException e) {                 // another version of the game
                dir = c.getMethod("getCacheDir").invoke(zfs);
            }
            String s = dir instanceof File ? ((File) dir).getPath() : dir instanceof String ? (String) dir : "";
            if (!s.isEmpty()) return Paths.get(s);
        } catch (Throwable ignored) {}                         // outside the game (the installer), or not set yet
        return homeZomboid();
    }

    /**
     * One of our settings files (RealBodyShape_*.txt), wherever the Lua wrote it last: ~/Zomboid/Lua (the game before
     * 42.23) or ~/Zomboid/mod_storage/&lt;one of our mods&gt;/ (42.23+), the newest one that is there; the old place when
     * there is none (the callers' "no file yet" stays as it was). ~/Zomboid = the game's user folder ({@link #zomboid}).
     */
    static Path luaFile(String name) {
        Path zomboid = zomboid();
        Path legacy = zomboid.resolve("Lua").resolve(name);
        Path best = null;
        long bestAt = Long.MIN_VALUE;
        try {
            if (Files.isRegularFile(legacy)) {
                best = legacy;
                bestAt = Files.getLastModifiedTime(legacy).toMillis();
            }
            for (String d : dirs(zomboid.resolve("mod_storage"))) {
                Path p = zomboid.resolve("mod_storage").resolve(d).resolve(name);
                if (!Files.isRegularFile(p)) continue;
                long at = Files.getLastModifiedTime(p).toMillis();
                if (best == null || at > bestAt) {
                    best = p;
                    bestAt = at;
                }
            }
        } catch (Throwable ignored) {}
        return best != null ? best : legacy;
    }

    /** our mods' folders in mod_storage (looked at every 5 s at most) */
    private static String[] dirs(Path root) {
        long now = System.nanoTime();
        if (now < dirsNext && root.equals(dirsRoot)) return storageDirs;
        dirsNext = now + 5_000_000_000L;
        dirsRoot = root;
        String[] r = new String[0];
        File[] all = root.toFile().listFiles();
        if (all != null) {
            java.util.List<String> ours = new java.util.ArrayList<>();
            for (File f : all) {
                if (f.isDirectory() && f.getName().toLowerCase(Locale.ROOT).startsWith("realbodyshape")) ours.add(f.getName());
            }
            r = ours.toArray(new String[0]);
        }
        storageDirs = r;
        return r;
    }

    private static void say(String s) {
        if (logs < 12) {
            logs++;
            RBSHook.log(s);
        }
    }

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            ClassLoader cl = ModFiles.class.getClassLoader();
            Class<?> cgi = Class.forName("zombie.gameStates.ChooseGameInfo", false, cl);
            Class<?> mod = Class.forName("zombie.gameStates.ChooseGameInfo$Mod", false, cl);
            getModDetails = cgi.getMethod("getModDetails", String.class);
            getCommonDir = mod.getMethod("getCommonDir");
            Class<?> lfw = Class.forName("zombie.Lua.LuaManager$GlobalObject$LuaFileWriter", false, cl);
            fileWriter = lfw.getConstructor(PrintWriter.class);
            storageRoot = Class.forName("zombie.Lua.ModStorage", false, cl).getDeclaredField("root");
            storageRoot.setAccessible(true);
            ready = true;
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("mod files: init failed, built shapes stay in the game's mod storage (not loaded): " + e);
        }
    }
}
