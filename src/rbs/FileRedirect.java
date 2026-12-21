package rbs;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Other mods' copies of the game's 3D pieces (2026-12-15, mox on the Workshop page: Visible Magazine Pouches makes the
 * chest rigs "mega bloated"). That mod's chest rigs and shoulder holsters are the game's own with open pouches added,
 * at paths of its own; the patch could only fit them roughly. Our Lua now builds them like the game's pieces (the
 * game piece's data, the added points following the points next to them) and writes them into Real Body Shape's own
 * folder at the same path. The game would never load those: it takes a path from the mod that has it and knows only
 * the files that were there when it started. The Lua lists the paths in the fit file (redirect=&lt;path&gt;); when the
 * game looks one of them up (ZomboidFileSystem.getString, which the model loader asks for .fbx, .glb, then .x), it gets
 * our file while that file is there. Only .x files under media/models_X, only the paths listed, only a file inside our
 * mod's common folder; anything else is the game's answer as it was.
 * <p>
 * Called from inside the game's file system (a synchronized method that runs for every file the game looks up), so the
 * first test is a few string checks, and nothing here touches RBSHook until a file is actually redirected.
 */
public final class FileRedirect {
    private FileRedirect() {}

    static final String KEY = "redirect";
    private static final String MOD = "RealBodyShape";
    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();

    /** lower-case path from media/models_x/ on -> the path as the Lua wrote it (the file's own case) */
    private static volatile Map<String, String> paths = Collections.emptyMap();
    private static volatile long cfgMtime = Long.MIN_VALUE;
    private static volatile File common;
    private static volatile long commonNext;
    private static final Set<String> said = Collections.synchronizedSet(new HashSet<>());
    private static volatile boolean warned;

    /**
     * ZomboidFileSystem.getString(asked) returned ret: our file instead, when asked is one of the listed models. Never
     * throws (it runs inside the game's file system): any trouble = the game's answer.
     */
    public static String lookedUp(String asked, String ret) {
        try {
            // ret == asked: the game found no file for it, or was asked for the path as it is (ignoreActiveFileMap)
            if (asked == null || ret == null || ret == asked) return ret;
            int n = asked.length();
            if (n < 16 || asked.charAt(n - 2) != '.') return ret;
            char c = asked.charAt(n - 1);
            if (c != 'x' && c != 'X') return ret;
            String key = key(asked);
            if (key == null) return ret;                      // (animations: media/anims_X)
            if (BUSY.get() != null) return ret;               // (the game's own calls from in here)
            BUSY.set(Boolean.TRUE);
            try {
                refresh();
                String path = paths.get(key);
                if (path == null) return ret;
                File f = target(path);
                if (f == null) return ret;
                if (said.add(key)) say("other mods' copies: " + path + " is loaded from Real Body Shape's folder (built for the body)");
                return f.getPath();
            } finally {
                BUSY.remove();
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                try {
                    RBSHook.warn("other mods' copies: looking up " + asked + " failed, the game's file is used: " + RBSHook.why(t));
                } catch (Throwable ignored) {
                    // (nothing may leave this method)
                }
            }
            return ret;
        }
    }

    private static void say(String s) {
        try {
            RBSHook.log(s);
        } catch (Throwable ignored) {
            // (a log line is not worth the game's file lookup)
        }
    }

    /** the path from media/models_x/ on, lower case, '/' (any folder before it dropped), or null */
    static String key(String p) {
        String low = p.replace('\\', '/').toLowerCase(Locale.ROOT);
        int i = low.lastIndexOf("media/models_x/");
        return i < 0 ? null : low.substring(i);
    }

    /** the fit file again when it changed (wherever the Lua wrote it last: ModFiles.luaFile) */
    private static void refresh() throws Exception {
        Path cfg = ModFiles.luaFile(PlayerFit.CONFIG);
        long m = Files.isRegularFile(cfg) ? Files.getLastModifiedTime(cfg).toMillis() : 0L;
        if (m == cfgMtime) return;
        Map<String, String> out = new HashMap<>();
        if (m != 0L) {
            for (String line : Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq < 0 || !line.substring(0, eq).trim().equals(KEY)) continue;
                String v = line.substring(eq + 1).trim().replace('\\', '/');
                String k = key(v);
                if (k == null) continue;
                String path = v.substring(v.toLowerCase(Locale.ROOT).lastIndexOf("media/models_x/"));
                if (path.toLowerCase(Locale.ROOT).endsWith(".x") && ModFiles.allowed(MOD, path)) out.put(k, path);
            }
        }
        cfgMtime = m;                                         // (read: not again until it changes)
        if (!out.equals(paths)) {
            if (!out.isEmpty() || !paths.isEmpty()) say("other mods' copies: " + out.size() + " model path(s) taken from Real Body Shape's folder when built");
            paths = out.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(out);
        }
    }

    /** our built file for this path: inside Real Body Shape's common folder and there, or null */
    private static File target(String path) throws Exception {
        File c = commonDir();
        if (c == null) return null;
        File f = new File(c, path).getCanonicalFile();
        if (!f.toPath().startsWith(c.toPath()) || !f.isFile()) return null;
        return f;
    }

    /** Real Body Shape's common folder (the one ModFiles writes into), looked for again every 10 s until found */
    private static File commonDir() throws Exception {
        File c = common;
        if (c != null) return c;
        long now = System.nanoTime();
        if (now < commonNext) return null;
        commonNext = now + 10_000_000_000L;
        ClassLoader cl = FileRedirect.class.getClassLoader();
        Class<?> cgi = Class.forName("zombie.gameStates.ChooseGameInfo", false, cl);
        Class<?> mod = Class.forName("zombie.gameStates.ChooseGameInfo$Mod", false, cl);
        Method details = cgi.getMethod("getModDetails", String.class), dir = mod.getMethod("getCommonDir");
        Object d = details.invoke(null, MOD);
        String s = d == null ? null : (String) dir.invoke(d);
        if (s == null || s.isEmpty()) return null;
        c = new File(s).getCanonicalFile();
        common = c;
        return c;
    }
}
