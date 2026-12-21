package rbs;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Zombie heights (part of "Real Body Shape - Zombie Bodies"): every zombie is a little taller or shorter.
 * Not a scale of the whole model - that makes the head, hands and feet grow with it, so tall zombies look like
 * giants and short ones like miniatures. Here the legs, the trunk, the neck and the arms get longer or shorter,
 * the head, hands and feet keep their size, and the whole body moves up or down so the feet stay on the ground.
 *
 * Done on the model-space bone matrices right after AnimationPlayer.UpdateSkinTransforms(): both animation paths
 * (a zombie's own tracks, and the shared tracks of crowds) call it once the pose is fresh, and the skin matrices
 * are only worked out later from these matrices. So the body and every clothing piece, held items (prop bones),
 * corpses in DeadBodyAtlas and the game's own hit points all follow. Only joint positions change, never a rotation:
 *     p'(bone) = p'(parent) + k * (p(bone) - p(parent))
 * The animation and the ragdoll read their own local bone transforms, so nothing builds up from frame to frame.
 * transformRootChildBones (a turn-around animation event) rebuilds these matrices too, so it is hooked as well.
 *
 * Never twice on the same pose: UpdateSkinTransforms is public, and a call that does not rebuild the matrices first
 * (another mod's, or anything else) would stretch the stretched pose again, so one zombie in a horde grew about k^20
 * times, some 15 m tall (a player's report, 2026-11-14, with Real Limbs and Visceral). So the matrices written last time
 * are kept for each AnimationPlayer: a pose that still holds one of them was not rebuilt and is left as it is. And as a
 * last guard, a segment whose length is already off from what it was in the first pose of that player (the skeleton's
 * own: the animations keep every bone's length) is left at that length instead of being stretched once more.
 *
 * A zombie's height is a stable hash of its looks (the fields saved with a corpse, like the body variant), so the
 * corpse keeps it and every machine in multiplayer agrees without syncing anything.
 * Config: ~/Zomboid/Lua/RealBodyShape_height.txt (enabled=1, spread=<percent at the extremes>).
 */
final class Height {
    static final String CONFIG = "RealBodyShape_height.txt";

    private static volatile boolean enabled = true;
    /** k = 1 +/- spread at the extremes, bell-shaped (sum of three uniforms): standard deviation = spread / 3 */
    private static volatile double spread = 0.15;
    private static long cfgMtime = -1, cfgNextCheck;
    private static volatile boolean failed, ready;

    private static Method apCharacter, apSkinning, apCount, apModelAt;
    private static Method sdNumBones, sdBoneAt, sdParent;
    private static Method mStore, mLoad, mInvert;
    private static Field fBoneName, fBoneOffset;
    private static Constructor<?> matrixCtor;

    /** character -> {k bits, valid-until nanos} */
    private static final Map<Object, long[]> byChar = Collections.synchronizedMap(new WeakHashMap<>());
    /** SkinningData -> what the skeleton needs */
    private static final Map<Object, Skel> skels = Collections.synchronizedMap(new WeakHashMap<>());
    /** AnimationPlayer -> what was written into its pose last time, and its segment lengths (pooled players come and go) */
    private static final Map<Object, Pose> poses = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<FloatBuffer> BUF = ThreadLocal.withInitial(() -> FloatBuffer.allocate(16));
    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);
    /** a stretched segment more than this much longer or shorter than in the player's first pose is not stretched again */
    static final float OFF = 0.06f;

    private static int diag;
    private static long drawn, summaryAt, again, offSegs;
    private static boolean againSaid, offSaid, nanSaid;
    private static double minK = 9, maxK = 0;

    private Height() {}

    static final class Skel {
        int n;
        int[] parent;
        /** the segment parent -> bone gets longer / shorter (false: head, hands, feet, root, props, skirt bones) */
        boolean[] scaled;
        int head = -1, lFoot = -1, rFoot = -1, lHand = -1, rHand = -1, prop1 = -1, prop2 = -1;
        int[] props = new int[0];
        /** model-space up (from the bind pose: feet -> head) */
        float[] up;
        boolean ok;
        String why = "";
    }

    static final class Pose {
        /** the translations written last time (n * 3), NaN where nothing was written */
        float[] out;
        /** each stretched segment's length in the first pose of this player (index = bone), not stretched by us yet */
        float[] len;
    }

    static final class Work {
        Object[] mats = new Object[0];
        float[][] m = new float[0][];
        float[] p = new float[0], q = new float[0];

        void size(int n) {
            if (mats.length >= n) return;
            mats = new Object[n];
            m = new float[n][16];
            p = new float[n * 3];
            q = new float[n * 3];
        }
    }

    // ---------------- hook (called from RBSHook after UpdateSkinTransforms / transformRootChildBones) ----------------

    /** the height each AnimationPlayer's pose got last (Bones.lengthMaps lengthens the pieces between the joints by it) */
    private static final Map<Object, Float> lastK = Collections.synchronizedMap(new WeakHashMap<>());

    static float kNow(Object player) {
        Float k = player == null ? null : lastK.get(player);
        return k == null ? 1f : k;
    }

    static void apply(Object player) throws Exception {
        apply(player, false);
    }

    /** quiet: the pose was stretched already on its way (RBSHook.afterModelTransforms) - finding it so is expected */
    static void apply(Object player, boolean quiet) throws Exception {
        float k;
        try {
            k = applyK(player, quiet);
        } catch (Exception e) {
            lastK.remove(player);
            throw e;
        }
        if (Float.isNaN(k)) return;                              // left as it was: the pose still holds the last height
        if (k == 1f) lastK.remove(player);
        else lastK.put(player, k);
    }

    /** the height the pose got now (1 = as the game), NaN when it was left as it was (not rebuilt since) */
    private static float applyK(Object player, boolean quiet) throws Exception {
        if (failed || player == null) return 1f;
        loadConfig();
        boolean heights = enabled && spread > 0;
        Bones.Info own = Bones.infoFor(player);              // a body with its own bone lengths (Bones), or null
        if (!ready) init();
        if (failed) return 1f;
        // a player's own height (Options > Mods > Real Body Shape > Height, 2026-11-29): whatever the zombie heights
        Object chr = apCharacter.invoke(player);
        boolean isPlayer = chr != null && playerClass != null && playerClass.isInstance(chr);
        // zombie heights off (sandbox 0): still the height a mod chose for its NPC (RealBodyShape.npcSetHeight) - Gab,
        // Steam discussion 2026-12-02: the height command did nothing with the heights at 0, the rest worked
        double k = isPlayer ? playerHeight(chr) : RBSHook.zombiesEnabled() ? factorFor(player, heights) : 1;
        boolean tall = Math.abs(k - 1) >= 0.002;
        if (!tall && own == null) return 1f;
        Object data = apSkinning.invoke(player);
        if (data == null) return 1f;
        Skel s = skelFor(data);
        if (!s.ok) return 1f;
        int n = (Integer) apCount.invoke(player);
        if (n != s.n) return 1f;
        if (own != null && own.n != n) own = null;
        if (!tall && own == null) return 1f;
        if (!stretch(player, s, n, tall ? (float) k : 1f, own == null ? null : own.delta, poseOf(player, n), quiet)) {
            summary();
            return Float.NaN;
        }
        if (own != null) Bones.posedOne();
        if (tall) {
            drawn++;
            if (k < minK) minK = k;
            if (k > maxK) maxK = k;
        }
        summary();
        return tall ? (float) k : 1f;
    }

    /** is this the pose of a player (IsoPlayer: the player, other mods' people made as players)? never throws */
    static boolean isPlayerPose(Object player) {
        if (failed || player == null) return false;
        try {
            if (!ready) init();
            if (failed || playerClass == null) return false;
            return playerClass.isInstance(apCharacter.invoke(player));
        } catch (Throwable t) {
            return false;
        }
    }

    private static Pose poseOf(Object player, int n) {
        Pose ps = poses.get(player);
        if (ps == null || (ps.len != null && ps.len.length != n)) {
            ps = new Pose();
            poses.put(player, ps);
        }
        return ps;
    }

    /** false when the pose is left as it is: it still holds what was written into it last time (not rebuilt since).
     *  delta (n * 3, or null): each joint's move from its offset in the animation, in its parent's frame (Bones) */
    private static boolean stretch(Object player, Skel s, int n, float k, float[] delta, Pose ps, boolean quiet) throws Exception {
        Work w = WORK.get();
        w.size(n);
        for (int i = 0; i < n; i++) {
            Object mt = apModelAt.invoke(player, i);
            if (mt == null) return false;
            w.mats[i] = mt;
            read(mt, w.m[i]);
        }
        boolean cv = colVec(w.m[s.head]);
        int tx = cv ? 12 : 3, ty = cv ? 13 : 7, tz = cv ? 14 : 11;
        float[] p = w.p, q = w.q;
        for (int i = 0; i < n; i++) {
            float[] m = w.m[i];
            p[i * 3] = m[tx];
            p[i * 3 + 1] = m[ty];
            p[i * 3 + 2] = m[tz];
        }
        if (stillOurs(p, ps.out, n)) {
            if (quiet) return false;
            again++;
            if (!againSaid) {
                againSaid = true;
                RBSHook.log("height: a zombie pose came back still stretched (not rebuilt since): left as it is, never"
                        + " stretched twice. Called from: " + caller());
            }
            return false;
        }
        if (ps.len == null) ps.len = lengths(p, s, n);           // a pose we never touched: the skeleton's own lengths
        float[] len = ps.len;                                    // null until a pose with every segment there was seen
        // joints, parents first (the game's own loop relies on that order too)
        int off = 0;
        for (int i = 0; i < n; i++) {
            int a = s.parent[i];
            if (a < 0) {
                q[i * 3] = p[i * 3];
                q[i * 3 + 1] = p[i * 3 + 1];
                q[i * 3 + 2] = p[i * 3 + 2];
                continue;
            }
            float f = 1f;
            if (s.scaled[i] && k != 1f) {
                f = k;
                if (len != null && Math.abs((float) Math.sqrt(dist2(p, i, a)) / len[i] - 1f) > OFF) {
                    f = 1f;                                      // already longer or shorter: stays as it is
                    off++;
                }
            }
            float dx = p[i * 3] - p[a * 3], dy = p[i * 3 + 1] - p[a * 3 + 1], dz = p[i * 3 + 2] - p[a * 3 + 2];
            if (delta != null) {
                float ex = delta[i * 3], ey = delta[i * 3 + 1], ez = delta[i * 3 + 2];
                if (ex != 0f || ey != 0f || ez != 0f) {
                    float[] ma = w.m[a];                         // the parent's axes in model space: its rotation's columns
                    if (cv) {
                        dx += ma[0] * ex + ma[4] * ey + ma[8] * ez;
                        dy += ma[1] * ex + ma[5] * ey + ma[9] * ez;
                        dz += ma[2] * ex + ma[6] * ey + ma[10] * ez;
                    } else {
                        dx += ma[0] * ex + ma[1] * ey + ma[2] * ez;
                        dy += ma[4] * ex + ma[5] * ey + ma[6] * ez;
                        dz += ma[8] * ex + ma[9] * ey + ma[10] * ez;
                    }
                }
            }
            q[i * 3] = q[a * 3] + f * dx;
            q[i * 3 + 1] = q[a * 3 + 1] + f * dy;
            q[i * 3 + 2] = q[a * 3 + 2] + f * dz;
        }
        if (off > 0) {
            offSegs += off;
            if (!offSaid) {
                offSaid = true;
                RBSHook.log("height: " + off + " segment(s) of a zombie pose were already longer or shorter than the"
                        + " skeleton's own: left at their length, not stretched again. Called from: " + caller());
            }
        }
        // prop bones hang from the root, not the hand: Prop1 (what the right hand holds) moves with the right hand, Prop2
        // with the left, any other with the hand it is closest to (by nearness the guard stance of a bat, the left hand
        // nearer to Prop1, made the weapon follow the left hand - GripIK.hold brings the other hand back to it)
        for (int j : s.props) {
            int h = j == s.prop1 && s.rHand >= 0 ? s.rHand : j == s.prop2 && s.lHand >= 0 ? s.lHand : nearest(p, j, s.lHand, s.rHand);
            if (h < 0) continue;
            for (int c = 0; c < 3; c++) q[j * 3 + c] = p[j * 3 + c] + (q[h * 3 + c] - p[h * 3 + c]);
        }
        // keep the lower foot where it was (up or down along the model's up axis)
        float[] up = s.up;
        float lowBefore = Math.min(dot(p, s.lFoot, up), dot(p, s.rFoot, up));
        float lowAfter = Math.min(dot(q, s.lFoot, up), dot(q, s.rFoot, up));
        float d = lowBefore - lowAfter;
        // numbers that are not numbers (an odd skeleton, a pose half made) are never written: the pose stays the game's
        boolean fine = Float.isFinite(d);
        for (int i = 0; fine && i < n * 3; i++) fine = Float.isFinite(q[i]);
        if (!fine) {
            if (!nanSaid) {
                nanSaid = true;
                RBSHook.log("height / bones: a pose gave numbers that are not finite - left as the game made it. Called from: " + caller());
            }
            return false;
        }
        // where the left hand was against the weapon in the animation, and where the weapon is now (GripIK.hold)
        if (s.prop1 >= 0 && s.lHand >= 0) GripIK.stash(player, p, q, s.lHand, s.prop1, up, d);
        float[] out = new float[n * 3];
        Arrays.fill(out, Float.NaN);
        ps.out = out;                                            // filled as written: a write that fails stays NaN
        for (int i = 0; i < n; i++) {
            float[] m = w.m[i];
            float x = q[i * 3] + up[0] * d, y = q[i * 3 + 1] + up[1] * d, z = q[i * 3 + 2] + up[2] * d;
            if (Math.abs(x - m[tx]) + Math.abs(y - m[ty]) + Math.abs(z - m[tz]) < 1e-7f) continue;
            m[tx] = x;
            m[ty] = y;
            m[tz] = z;
            write(w.mats[i], m);
            out[i * 3] = x;
            out[i * 3 + 1] = y;
            out[i * 3 + 2] = z;
        }
        return true;
    }

    /** does the pose still hold one of the translations written last time? (a rebuilt one holds none of them: the game
     *  makes every matrix anew, from the animation or the local bones) */
    static boolean stillOurs(float[] p, float[] out, int n) {
        if (out == null || out.length != n * 3) return false;
        for (int i = 0; i < n; i++) {
            float x = out[i * 3];
            if (Float.isNaN(x)) continue;
            if (p[i * 3] == x && p[i * 3 + 1] == out[i * 3 + 1] && p[i * 3 + 2] == out[i * 3 + 2]) return true;
        }
        return false;
    }

    /** the length of each stretched segment (0 for the others); null if one is not there (a pose not made yet, or a
     *  limb another mod folded away): the reference is then taken from a later pose */
    static float[] lengths(float[] p, Skel s, int n) {
        float[] len = new float[n];
        for (int i = 0; i < n; i++) {
            if (!s.scaled[i]) continue;
            len[i] = (float) Math.sqrt(dist2(p, i, s.parent[i]));
            if (!(len[i] > 1e-3f)) return null;                  // under 1 mm (the shortest, the clavicle, is 29 mm)
        }
        return len;
    }

    /** who called UpdateSkinTransforms / transformRootChildBones this time (for the log; our own frames left out) */
    static String caller() {
        StringBuilder b = new StringBuilder();
        int shown = 0;
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            String c = e.getClassName();
            if (c.startsWith("rbs.") || c.startsWith("rbszb.") || c.startsWith("java.lang.reflect.")
                    || c.startsWith("jdk.internal.") || c.startsWith("sun.reflect.")) continue;
            if (shown++ > 0) b.append(" < ");
            b.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(e.getMethodName());
            if (shown >= 8) break;
        }
        return b.length() == 0 ? "?" : b.toString();
    }

    private static int nearest(float[] p, int j, int a, int b) {
        if (a < 0) return b;
        if (b < 0) return a;
        return dist2(p, j, a) <= dist2(p, j, b) ? a : b;
    }

    private static float dist2(float[] p, int i, int j) {
        float x = p[i * 3] - p[j * 3], y = p[i * 3 + 1] - p[j * 3 + 1], z = p[i * 3 + 2] - p[j * 3 + 2];
        return x * x + y * y + z * z;
    }

    private static float dot(float[] p, int i, float[] u) {
        return p[i * 3] * u[0] + p[i * 3 + 1] * u[1] + p[i * 3 + 2] * u[2];
    }

    // ---------------- who gets which height ----------------

    /** the player's ModData: 1 = as the game (RealBodyShapeStyle.lua writeHeight; sliders -10 .. +10 %) */
    static final String PLAYER_KEY = "RBS_PlayerHeight";
    static final double PLAYER_MIN = 0.85, PLAYER_MAX = 1.15;
    private static Class<?> playerClass;
    private static boolean playerSaid;

    /** a player's height from its ModData (read again every 2 s), 1 when it has none or a value out of range */
    static double playerHeight(Object chr) {
        long now = System.nanoTime();
        long[] e = byChar.get(chr);
        if (e != null && now < e[1]) return Double.longBitsToDouble(e[0]);
        double v = RBSHook.modDataNumber(chr, PLAYER_KEY);
        double k = v >= PLAYER_MIN && v <= PLAYER_MAX ? v : 1;
        byChar.put(chr, new long[]{ Double.doubleToLongBits(k), now + 2_000_000_000L });
        if (Math.abs(k - 1) >= 0.002 && !playerSaid) {
            playerSaid = true;
            RBSHook.log(String.format(Locale.ROOT, "height: a player x%.3f (its own, from the Options)", k));
        }
        return k;
    }

    /** roll: zombie heights on (each zombie its own); off, every zombie stays x1 but an NPC whose height a mod chose */
    static double factorFor(Object player, boolean roll) throws Exception {
        Object chr = apCharacter.invoke(player);
        if (chr != null) {
            long now = System.nanoTime();
            long[] e = byChar.get(chr);
            if (e != null && now < e[1]) return Double.longBitsToDouble(e[0]);
            double k = 1;
            if (!roll) {
                k = chosenNpcHeight(chr);
            } else if (RBSHook.isLiveZombie(chr)) {
                Object visual = RBSHook.visualOf(chr);
                if (visual != null) {
                    // another mod's NPC / companion: the height it got when first seen (the usual roll), remembered by
                    // the looks that mod gives it (RBSHook.npcHash) - the skin / body hair indexes are new on every
                    // zombie it spawns for the same companion (Stay With Me: short one day, tall the next; user,
                    // 2026-11-18: "just remember the value"); its corpse, drawn from a copy, finds it in npcByLooks
                    // A height the Lua chose for it (RBS_HeightSet: kept with the NPC's weight, RealBodyShape.npcSetHeight)
                    // comes first; the height used is written back as RBS_Height for the Lua to keep
                    boolean npc = RBSHook.isNpc(chr);
                    int hash = RBSHook.visualHash(visual);
                    if (npc) {
                        double set = RBSHook.modDataNumber(chr, HEIGHT_SET_KEY);
                        k = set >= 0.5 && set <= 1.5 ? set : rememberedHeight(RBSHook.npcHash(visual), factorOf(hash));
                        RBSHook.setModDataNumber(chr, HEIGHT_KEY, Math.round(k * 10000) / 10000.0);
                        npcByLooks.put(hash, k);
                        NpcHeads.noteHeight(visual, k);                 // its info window's preview: the same height
                    } else {
                        k = factorOf(hash);
                    }
                    if (e == null && diag++ < 10) RBSHook.log(String.format(Locale.ROOT, "height: %s x%.3f", npc ? "another mod's NPC" : "zombie", k));
                }
            }
            byChar.put(chr, new long[]{ Double.doubleToLongBits(k), now + 2_000_000_000L });
            return k;
        }
        Object visual = Limbs.animatedVisual(player);       // corpse in DeadBodyAtlas
        if (visual == null) return 1;
        if (!RBSHook.isZombieVisual(visual)) {
            // a UI preview of another mod's NPC (its info window): that NPC's height; any other preview as it is
            Double k = NpcHeads.previewOf(visual) != null ? NpcHeads.heightOf(visual) : null;
            return k != null ? k : 1;
        }
        int hash = RBSHook.visualHash(visual);
        Double npc = npcByLooks.get(hash);
        return npc != null ? npc : roll ? factorOf(hash) : 1;
    }

    /** zombie heights off: a live NPC's height chosen by its mod (RBS_HeightSet, 0.5..1.5), else 1. Only a chosen one is
     *  written back as RBS_Height and remembered for its corpse and preview: x1 here is no height of its own */
    private static double chosenNpcHeight(Object chr) throws Exception {
        if (!RBSHook.isLiveZombie(chr) || !RBSHook.isNpc(chr)) return 1;
        double set = RBSHook.modDataNumber(chr, HEIGHT_SET_KEY);
        if (!(set >= 0.5 && set <= 1.5)) return 1;
        RBSHook.setModDataNumber(chr, HEIGHT_KEY, Math.round(set * 10000) / 10000.0);
        Object visual = RBSHook.visualOf(chr);
        if (visual != null) {
            npcByLooks.put(RBSHook.visualHash(visual), set);
            NpcHeads.noteHeight(visual, set);
        }
        if (!chosenSaid) {
            chosenSaid = true;
            RBSHook.log(String.format(Locale.ROOT, "height: another mod's NPC x%.3f - chosen for it (zombie heights are off)", set));
        }
        return set;
    }

    private static boolean chosenSaid;

    /** the heights of other mods' NPCs, kept between sessions: ~/Zomboid/Lua/RealBodyShape_npc_heights.txt, one line
     *  "&lt;npcHash&gt;=&lt;factor&gt;" each (a companion keeps the height it had the first time; the file can be deleted) */
    static final String NPC_FILE = "RealBodyShape_npc_heights.txt";
    /** NPC ModData: the height the Lua chose (0.5..1.5, read) and the one in use (written) */
    static final String HEIGHT_SET_KEY = "RBS_HeightSet", HEIGHT_KEY = "RBS_Height";
    static final int NPC_KEEP = 500;                   // the oldest lines go past this many
    private static java.util.LinkedHashMap<Integer, Double> npcHeights;
    /** null until first needed: then in the game's user folder (ModFiles.zomboid) */
    static Path npcFile;

    static synchronized double rememberedHeight(int key, double first) {
        if (npcFile == null) npcFile = ModFiles.zomboid().resolve("Lua").resolve(NPC_FILE);
        if (npcHeights == null) {
            npcHeights = new java.util.LinkedHashMap<>();
            try {
                // (a player with a user folder of their own: until 2026-12-20 the heights were kept in the usual one)
                Path from = Files.isRegularFile(npcFile) ? npcFile : ModFiles.homeZomboid().resolve("Lua").resolve(NPC_FILE);
                if (Files.isRegularFile(from)) {
                    for (String line : Files.readAllLines(from, StandardCharsets.UTF_8)) {
                        int eq = line.indexOf('=');
                        if (eq <= 0 || line.startsWith("#")) continue;
                        try {
                            double v = Double.parseDouble(line.substring(eq + 1).trim());
                            if (v > 0.5 && v < 1.5) npcHeights.put(Integer.parseInt(line.substring(0, eq).trim()), v);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                RBSHook.log("height: " + npcHeights.size() + " NPC / companion height(s) remembered from " + NPC_FILE);
            } catch (Throwable t) {
                RBSHook.log("height: could not read " + npcFile + " (" + t + ") - NPC heights start anew");
            }
        }
        Double v = npcHeights.get(key);
        if (v != null) return v;
        npcHeights.put(key, first);
        while (npcHeights.size() > NPC_KEEP) npcHeights.remove(npcHeights.keySet().iterator().next());
        StringBuilder b = new StringBuilder("# Real Body Shape: the heights of other mods' NPCs / companions (by their looks). Delete to roll them again.\n");
        for (Map.Entry<Integer, Double> e : npcHeights.entrySet())
            b.append(e.getKey()).append('=').append(String.format(Locale.ROOT, "%.4f", e.getValue())).append('\n');
        try {
            Files.createDirectories(npcFile.getParent());
            Files.write(npcFile, b.toString().getBytes(StandardCharsets.UTF_8));
            RBSHook.log(String.format(Locale.ROOT, "height: a new NPC / companion - x%.3f, remembered (%d in %s)", first, npcHeights.size(), NPC_FILE));
        } catch (Throwable t) {
            RBSHook.log("height: could not write " + npcFile + " (" + t + ") - kept for this session only");
        }
        return first;
    }

    /** the height of another mod's NPC seen this session, by the usual hash of its looks (for its corpse) */
    private static final Map<Integer, Double> npcByLooks = Collections.synchronizedMap(new java.util.LinkedHashMap<Integer, Double>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Double> eldest) {
            return size() > 256;
        }
    });

    /** bell-shaped 1 +/- spread from the visual hash (mixed apart from the body variant's own use of it) */
    static double factorOf(int hash) {
        long x = (hash & 0xFFFFFFFFL) * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        x ^= x >>> 31;
        double u = ((x & 0xFFFF) + ((x >>> 16) & 0xFFFF) + ((x >>> 32) & 0xFFFF)) / 65536.0;   // 0 .. 3
        return 1 + spread * (u / 1.5 - 1);
    }

    // ---------------- skeleton ----------------

    static Skel skelFor(Object data) throws Exception {
        Skel s = skels.get(data);
        if (s != null) return s;
        s = new Skel();
        int n = (Integer) sdNumBones.invoke(data);
        s.n = n;
        s.parent = new int[n];
        s.scaled = new boolean[n];
        String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            Object b = sdBoneAt.invoke(data, i);
            Object nm = b == null ? null : fBoneName.get(b);
            names[i] = nm == null ? "" : nm.toString().toLowerCase(Locale.ROOT);
            s.parent[i] = (Integer) sdParent.invoke(data, i);
        }
        boolean order = true;
        List<Integer> props = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (s.parent[i] >= i) order = false;
            String nm = names[i];
            if (nm.endsWith("_head")) s.head = i;
            else if (nm.endsWith("_l_foot")) s.lFoot = i;
            else if (nm.endsWith("_r_foot")) s.rFoot = i;
            else if (nm.endsWith("_l_hand")) s.lHand = i;
            else if (nm.endsWith("_r_hand")) s.rHand = i;
            if (nm.contains("prop")) props.add(i);
            if (nm.endsWith("_prop1")) s.prop1 = i;
            else if (nm.endsWith("_prop2")) s.prop2 = i;
            s.scaled[i] = s.parent[i] >= 0 && s.parent[i] < n && scales(nm, names[s.parent[i]]);
        }
        s.props = props.stream().mapToInt(Integer::intValue).toArray();
        if (!order) s.why = "bones not in parent-first order";
        else if (s.head < 0 || s.lFoot < 0 || s.rFoot < 0) s.why = "no head / feet";
        else s.up = upAxis(data, s);
        s.ok = s.why.isEmpty() && s.up != null;
        if (s.up == null && s.why.isEmpty()) s.why = "no bind pose";
        if (diag++ < 10) {
            int c = 0;
            for (boolean b : s.scaled) if (b) c++;
            RBSHook.log("height: skeleton with " + n + " bones, " + c + " segments stretch, " + s.props.length + " prop bone(s)"
                    + (s.ok ? String.format(Locale.ROOT, ", up = (%.2f, %.2f, %.2f)", s.up[0], s.up[1], s.up[2]) : " - skipped: " + s.why));
        }
        skels.put(data, s);
        return s;
    }

    /** does the segment parent -> bone get longer / shorter? not inside the head, hands or feet, not from the root */
    static boolean scales(String nm, String parent) {
        if (parent.isEmpty() || parent.equals("bip01") || parent.startsWith("dummy") || parent.contains("translation")) return false;
        if (parent.endsWith("_head") || parent.endsWith("_hand") || parent.endsWith("_foot")) return false;
        for (String x : new String[]{ "finger", "toe", "prop", "dress", "translation", "dummy", "nub" })
            if (nm.contains(x) || parent.contains(x)) return false;
        return true;
    }

    /** model-space up: from between the feet to the head in the bind pose (inverse of each bone's offset matrix) */
    @SuppressWarnings("unchecked")
    private static float[] upAxis(Object data, Skel s) throws Exception {
        List<Object> offsets = (List<Object>) fBoneOffset.get(data);
        if (offsets == null) return null;
        float[] h = bindPos(offsets, s.head), l = bindPos(offsets, s.lFoot), r = bindPos(offsets, s.rFoot);
        if (h == null || l == null || r == null) return null;
        float x = h[0] - (l[0] + r[0]) / 2, y = h[1] - (l[1] + r[1]) / 2, z = h[2] - (l[2] + r[2]) / 2;
        float len = (float) Math.sqrt(x * x + y * y + z * z);
        if (len < 1e-6f) return null;
        // the poses stand along +y (every skeleton of the game's own: 0.00, 1.00, -0.03). Another mod's body file can lie in
        // a space of its own (Showcase's woman on her back, 2026-12-20): its bind pose says nothing about the poses, and
        // the feet would be kept on the ground along the wrong axis
        if (!(y / len > 0.9f)) return new float[]{ 0f, 1f, 0f };
        return new float[]{ x / len, y / len, z / len };
    }

    private static float[] bindPos(List<Object> offsets, int i) throws Exception {
        if (i < 0 || i >= offsets.size() || offsets.get(i) == null) return null;
        Object inv = matrixCtor.newInstance();
        if (mInvert.invoke(null, offsets.get(i), inv) == null) return null;
        float[] m = new float[16];
        read(inv, m);
        return colVec(m) ? new float[]{ m[12], m[13], m[14] } : new float[]{ m[3], m[7], m[11] };
    }

    // ---------------- matrices ----------------

    /** true when the translation lives in m30..m32 (LWJGL column-vector layout) rather than m03..m23 */
    private static boolean colVec(float[] m) {
        return Math.abs(m[3]) + Math.abs(m[7]) + Math.abs(m[11]) <= Math.abs(m[12]) + Math.abs(m[13]) + Math.abs(m[14]);
    }

    private static void read(Object matrix, float[] out) throws Exception {
        FloatBuffer buf = BUF.get();
        buf.clear();
        mStore.invoke(matrix, buf);
        buf.rewind();
        buf.get(out, 0, 16);
    }

    private static void write(Object matrix, float[] m) throws Exception {
        FloatBuffer buf = BUF.get();
        buf.clear();
        buf.put(m, 0, 16);
        buf.rewind();
        mLoad.invoke(matrix, buf);
    }

    // ---------------- setup ----------------

    private static void summary() {
        long now = System.nanoTime();
        if (now < summaryAt) return;
        summaryAt = now + 60_000_000_000L;
        RBSHook.log(String.format(Locale.ROOT, "height: %d zombie pose(s) stretched so far, x%.3f .. x%.3f", drawn, minK, maxK)
                + (again > 0 ? "; " + again + " call(s) on a pose still stretched, left as it was" : "")
                + (offSegs > 0 ? "; " + offSegs + " segment(s) already off their length, not stretched again" : ""));
    }

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            if (!RBSHook.ensureInit()) throw new IllegalStateException("RBSHook not ready");
            ClassLoader cl = Height.class.getClassLoader();
            Class<?> ap = Class.forName("zombie.core.skinnedmodel.animation.AnimationPlayer", false, cl);
            Class<?> sd = Class.forName("zombie.core.skinnedmodel.model.SkinningData", false, cl);
            Class<?> sb = Class.forName("zombie.core.skinnedmodel.model.SkinningBone", false, cl);
            Class<?> m4 = Class.forName("org.lwjgl.util.vector.Matrix4f", false, cl);
            apCharacter = ap.getMethod("getIsoGameCharacter");
            apSkinning = ap.getMethod("getSkinningData");
            apCount = ap.getMethod("getModelTransformsCount");
            apModelAt = ap.getMethod("getModelTransformAt", int.class);
            sdNumBones = sd.getMethod("numBones");
            sdBoneAt = sd.getMethod("getBoneAt", int.class);
            sdParent = sd.getMethod("getParentBoneIdx", int.class);
            fBoneName = sb.getField("name");
            fBoneOffset = sd.getField("boneOffset");
            mStore = m4.getMethod("store", FloatBuffer.class);
            mLoad = m4.getMethod("load", FloatBuffer.class);
            mInvert = m4.getMethod("invert", m4, m4);
            matrixCtor = m4.getConstructor();
            try {
                playerClass = Class.forName("zombie.characters.IsoPlayer", false, cl);
            } catch (Throwable t) {
                playerClass = null;                               // no players' heights then (zombies' go on)
            }
            ready = true;
            RBSHook.log(String.format(Locale.ROOT, "height ready - zombies x%.2f .. x%.2f (legs, trunk, neck, arms; head, hands, feet keep their size)", 1 - spread, 1 + spread));
        } catch (Throwable t) {
            failed = true;
            RBSHook.warn("height init failed, zombies keep the vanilla height: " + t);
        }
    }

    private static void loadConfig() {
        long now = System.nanoTime();
        if (now < cfgNextCheck) return;
        cfgNextCheck = now + 5_000_000_000L;
        try {
            Path p = ModFiles.luaFile(CONFIG);
            if (!Files.exists(p)) return;
            long mt = Files.getLastModifiedTime(p).toMillis();
            if (mt == cfgMtime) return;
            cfgMtime = mt;
            boolean en = enabled;
            double sp = spread;
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq < 0 || line.trim().startsWith("#")) continue;
                String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "enabled": en = !(v.equals("0") || v.equalsIgnoreCase("false")); break;
                        case "spread": sp = Math.max(0, Math.min(40, Double.parseDouble(v))) / 100.0; break;
                        default: break;
                    }
                } catch (NumberFormatException ignored) {}
            }
            enabled = en;
            spread = sp;
            byChar.clear();
            minK = 9;
            maxK = 0;
            RBSHook.log(String.format(Locale.ROOT, "height config: enabled=%s spread=+/-%.1f%%", en, sp * 100));
        } catch (Exception e) {
            RBSHook.warn("height config: " + e);
        }
    }
}
