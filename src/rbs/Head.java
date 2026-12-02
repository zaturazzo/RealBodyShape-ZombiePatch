package rbs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Which head the HD body wears (RealBodyShape_HD's "Face" option, kept per character; 2026-11-16, a second local
 * face): ~/Zomboid/Lua/RealBodyShape_head.txt, written by that Lua, one line "head=&lt;id&gt;".
 *   no file / no line / "head=" : the head files at the top of the folders (media/textures/RBSHeadFace/...,
 *                                  RBSHeadMakeUp/...: one head, as before)
 *   "head=game"                  : none - the game's own face (our RBSFace layer, the game's makeup, no eyeballs)
 *   "head=&lt;id&gt;"            : that head's own folders (RBSHeadFace/&lt;id&gt;/..., RBSHeadMakeUp/&lt;id&gt;/...)
 * The file is looked at no more than twice a second. generation() goes up whenever the choice changes, so FaceLayer
 * and Eyes drop what they worked out for the old head.
 * "hairfit.female=&lt;12 numbers&gt;" (2026-12-01): the women's head is another shape than the game's, which every
 * hairstyle is made for (RealBodyShape_HD's whole bodies: the back and crown 1-2 cm out of it, the scalp came through
 * the hair) - an affine map x' = A x + t (row by row: a00 a01 a02 tx a10 ...) in the body's bind space, worked out
 * offline per head (hair_fit.py), that PlayerFit gives the hair of a woman wearing that body.
 */
final class Head {
    static final String CONFIG = "RealBodyShape_head.txt";
    static final String NONE = "game";

    private static volatile String id = "";
    private static volatile float[] hairFit;      // the women's hair map, or null
    private static volatile int hairGen;
    private static volatile int generation;
    private static volatile long nextCheck;
    private static long mtime = Long.MIN_VALUE;
    private static boolean logged;

    private Head() {}

    private static void poll() {
        long now = System.nanoTime();
        if (now < nextCheck) return;
        synchronized (Head.class) {
            if (now < nextCheck) return;
            nextCheck = now + 500_000_000L;
            String v = "";
            float[] hf = null;
            try {
                Path p = ModFiles.luaFile(CONFIG);
                long mt = Files.exists(p) ? Files.getLastModifiedTime(p).toMillis() : Long.MIN_VALUE + 1;
                if (mt == mtime) return;
                mtime = mt;
                if (mt != Long.MIN_VALUE + 1) {
                    for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                        String t = line.trim();
                        if (t.startsWith("head=")) v = clean(t.substring(5).trim());
                        else if (t.startsWith("hairfit.female=")) hf = map(t.substring(15));
                    }
                }
            } catch (Exception e) {
                RBSHook.warn("head choice: " + e);
                return;
            }
            if (!java.util.Arrays.equals(hf, hairFit)) {
                hairFit = hf;
                hairGen++;
                RBSHook.log(hf == null ? "head: the women's hair as the game makes it"
                        : String.format(java.util.Locale.ROOT, "head: the women's hair fitted to the head's shape (x%.3f %.3f %.3f, +%.1f %.1f %.1f cm)",
                        hf[0], hf[5], hf[10], hf[3] * 180.8f, hf[7] * 180.8f, hf[11] * 180.8f));
            }
            if (!v.equals(id) || !logged) {
                if (!v.equals(id)) generation++;
                id = v;
                logged = true;
                RBSHook.log("head: " + (v.isEmpty() ? "the head files at the top of the folders (if any)"
                        : NONE.equals(v) ? "none - the game's own face" : "'" + v + "' (its own folders)"));
            }
        }
    }

    /** a folder name: letters, digits, '_' and '-' only (anything else: as if there were no choice) */
    private static String clean(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return "";
        }
        return s;
    }

    /** 12 numbers, a map near the identity (each linear entry within 0.5 of it, the shift within 0.1 units ~18 cm) */
    private static float[] map(String s) {
        String[] f = s.split(",");
        if (f.length != 12) return null;
        float[] a = new float[12];
        try {
            for (int i = 0; i < 12; i++) a[i] = Float.parseFloat(f[i].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) if (!(Math.abs(a[r * 4 + c] - (r == c ? 1f : 0f)) <= 0.5f)) return null;
            if (!(Math.abs(a[r * 4 + 3]) <= 0.1f)) return null;
        }
        return a;
    }

    /** the women's hair map (see above), or null */
    static float[] hairFit() { poll(); return hairFit; }

    /** goes up whenever hairFit() changes */
    static int hairGeneration() { poll(); return hairGen; }

    static int generation() { poll(); return generation; }

    /** the game's own face: no head layer, makeup or eyeballs */
    static boolean none() { poll(); return NONE.equals(id); }

    /** the chosen head's sub-folder ("&lt;head&gt;/"), or "" for the files at the top */
    static String sub() {
        poll();
        String i = id;
        return i.isEmpty() || NONE.equals(i) ? "" : i + "/";
    }
}
