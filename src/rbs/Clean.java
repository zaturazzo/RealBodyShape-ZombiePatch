package rbs;

import java.io.File;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zombies wear untouched copies of the clothes (part of "Real Body Shape - Zombie Bodies").
 * The main mod reshapes the player's 3D clothes by rewriting the model files in its own folder, and every character
 * wearing the same piece loads that same file: zombies of the player's sex wore the player's shape, and Fit then
 * pushed it out once more for a fat zombie. The Zombie Bodies mod ships the untouched files a second time under
 * media/models_X/RBSClean/ (another data mod can do the same for its own); when a zombie - alive, or a
 * corpse drawn by DeadBodyAtlas - gets a clothing model that has such a copy, the copy is loaded instead.
 * The player and everyone else keep the normal path. A copy is used only when it is the same file type the game
 * would load for the original name (a mod's .fbx must not turn into the vanilla .x). That also keeps the pieces Tomb's
 * Player Body - Compatibility makes for Tomb's body on zombies: with the Tomb add-on the zombie bodies are Tomb's shape
 * too (RealBodyShapeTomb builds Skinned/Zombie/*.fbx), so those pieces fit them (a try on 2026-11-18 that gave zombies
 * the game's own piece instead was taken back the same day, before any release).
 */
final class Clean {
    static final String DIR = "rbsclean/";
    private static final String[] EXTS = { ".fbx", ".glb", ".x" };     // the game's own order
    private static volatile boolean failed, ready;
    private static Object fileSystem;
    private static Method getString, amVisual;
    /** mesh name -> the copy's name, "" = no copy (or not usable) */
    private static final Map<String, String> cache = new ConcurrentHashMap<>();
    /** set while an AnimatedModel builds the clothes of a zombie corpse (no character is passed then) */
    private static final ThreadLocal<Boolean> CORPSE = new ThreadLocal<>();
    private static int diag;
    private static long used, summaryAt;

    private Clean() {}

    static Boolean enter(boolean zombieCorpse) {
        Boolean prev = CORPSE.get();
        CORPSE.set(zombieCorpse);
        return prev;
    }

    static void exit(Boolean prev) {
        if (prev == null) CORPSE.remove(); else CORPSE.set(prev);
    }

    static boolean isZombieModel(Object model) throws Exception {
        if (model == null || !RBSHook.ensureInit()) return false;
        Method m = amVisual;
        if (m == null || m.getDeclaringClass() != model.getClass()) {
            m = model.getClass().getMethod("getHumanVisual");
            amVisual = m;
        }
        Object visual = m.invoke(model);
        // a UI preview of another mod's NPC is dressed like that NPC: the untouched copies (fitted to its body by Fit);
        // so is the corpse of another mod's person (Others.looksOf: the body it wore alive)
        return RBSHook.isZombieVisual(visual) || NpcHeads.previewOf(visual) != null || Others.looksOf(visual) != null;
    }

    /** a live zombie, or (no character passed) the corpse of one whose clothes an AnimatedModel builds right now */
    static boolean isZombieWearer(Object chr) throws Exception {
        return chr != null ? RBSHook.isLiveZombie(chr) : Boolean.TRUE.equals(CORPSE.get());
    }

    /** the mesh name to load for this character: the untouched copy for a zombie when there is one, else as given */
    static Object meshFor(Object mesh, Object chr) throws Exception {
        if (failed || !(mesh instanceof String)) return mesh;
        // a zombie, or another player in multiplayer (the reshaped files are this machine's own player's shape)
        boolean zombie = RBSHook.zombiesEnabled() && isZombieWearer(chr);
        if (!zombie && !Others.wearsVariant(chr)) return mesh;
        if (!ready) init();
        if (failed) return mesh;
        String name = (String) mesh;
        String c = cache.get(name);
        if (c == null) {
            c = resolve(name);
            cache.put(name, c);
            if (!c.isEmpty() && diag < 6) {
                diag++;
                RBSHook.log("clothes: zombies wear the untouched copy " + c + " (the player keeps " + name + ")");
            }
        }
        if (c.isEmpty()) return mesh;
        summary();
        return c;
    }

    // ---------------- where the game would find a model file ----------------

    /** same rules as FileTask_AbstractLoadModel: a name with "media/" or an extension is a file, else try the types */
    private static String resolve(String name) throws Exception {
        String n = name.replace('\\', '/');
        String lower = n.toLowerCase(Locale.ROOT);
        if (lower.startsWith("x:")) {
            n = n.substring(2);
            lower = lower.substring(2);
        }
        if (lower.contains(DIR)) return "";                    // already a copy
        String clean, full, cleanFull;
        if (lower.contains("media/")) {
            int mx = lower.indexOf("models_x/");
            if (mx < 0) return "";
            clean = n.substring(0, mx + 9) + DIR + n.substring(mx + 9);
            full = n;
            cleanFull = clean;
        } else {
            clean = DIR + n;
            full = "media/models_X/" + n;
            cleanFull = "media/models_X/" + clean;
        }
        String last = lower.substring(lower.lastIndexOf('/') + 1);
        if (last.contains(".")) return exists(cleanFull) ? clean : "";
        String ext = firstExisting(full);
        if (ext == null || !ext.equals(firstExisting(cleanFull))) return "";
        // another mod's body for the women or the men (2026-12-20): its own .x of a piece, refitted to that body, is the
        // one loaded - the copy stands in only for the files Real Body Shape rewrites for the player
        if (RBSHook.bodiesLeft() && !ours(full + ext)) return "";
        return clean;
    }

    /** the file loaded for this path is one of Real Body Shape's mods' */
    private static boolean ours(String path) throws Exception {
        Object p = getString.invoke(fileSystem, path);
        return p != null && p.toString().replace('\\', '/').toLowerCase(Locale.ROOT).contains("/mods/realbodyshape");
    }

    /** the config changed whose bodies are left to another mod: the names are looked up again */
    static void forget() {
        cache.clear();
    }

    /** the file the game would load for a model path without its extension (the first type that exists, across the
     *  mods), or null - RBSHook: is a zombie variant body Zombie Bodies' own .x or another mod's */
    static String whereIs(String base) {
        try {
            if (!ready) init();
            if (failed) return null;
            for (String e : EXTS) {
                Object p = getString.invoke(fileSystem, base + e);
                if (p != null && new File(p.toString()).isFile()) return p.toString();
            }
        } catch (Throwable t) {
            RBSHook.warn("could not tell where " + base + " is loaded from: " + t);
        }
        return null;
    }

    /** the file the game has for this path across the mods (media/... with its extension), or null */
    static String fileOf(String path) {
        try {
            if (!ready) init();
            Object p = failed ? null : getString.invoke(fileSystem, path);
            return p != null && new File(p.toString()).isFile() ? p.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstExisting(String base) throws Exception {
        for (String e : EXTS) if (exists(base + e)) return e;
        return null;
    }

    private static boolean exists(String path) throws Exception {
        Object p = getString.invoke(fileSystem, path);
        return p != null && new File(p.toString()).isFile();
    }

    private static void summary() {
        used++;
        long now = System.nanoTime();
        if (now < summaryAt) return;
        summaryAt = now + 60_000_000_000L;
        RBSHook.log("clothes: " + used + " zombie clothing piece(s) loaded from untouched copies so far (" + cache.size() + " model name(s) checked)");
    }

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            Class<?> zfs = Class.forName("zombie.ZomboidFileSystem", false, Clean.class.getClassLoader());
            fileSystem = zfs.getField("instance").get(null);
            getString = zfs.getMethod("getString", String.class);
            ready = true;
            RBSHook.log("clothes: zombies use untouched clothing copies from media/models_X/RBSClean when there are any");
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("clothes copies init failed, zombies share the player's clothing files: " + e);
        }
    }
}
