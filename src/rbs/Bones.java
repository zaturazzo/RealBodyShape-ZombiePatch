package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A body with bone lengths of its own (2026-11-29): a body made to its own proportions keeps them in game.
 *
 * The game takes every bone's offset from its parent from the animation, not from the body: every clip (the women's
 * Kate_* too) carries the men's lengths - the body's bind pose only skins it. So a body whose joints sit elsewhere (a
 * shorter upper arm, narrower shoulders) was pulled back to the men's skeleton and bent out of shape (the game's own
 * women's body already is: its shoulder joints 1.4 cm in from the men's, the upper arm 1.1 cm longer).
 *
 * For the body models the mod that brings the body names in ~/Zomboid/Lua/RealBodyShape_bones.txt (female=1 / male=1,
 * written in this session; keep=1: a hand-made file, any age) every pose gets each joint's offset from its parent
 * moved by delta = (the body's own bind offset) - (the game's), in the parent's frame, inside Height's pass (one pass,
 * one guard against stretching a pose twice; then the lower foot back where it was, props with the hands):
 *   - the chain bones (spine, neck, head, upper arm, forearm, hand, calf, foot) by length only, MIN..MAX times the
 *     game's, along the body's own direction;
 *   - the shoulder (clavicle) and hip (thigh) joints in any direction, FREE at most (they move in the animations too:
 *     the move is added to the animation's own offset, so a shrug or a hip swing stays).
 * The game's offsets: the men's body (the animations' own skeleton) at run time; the lengths of the chain bones as
 * the clips have them when the men's body is one of these bodies too (the clavicle / thigh then keep the game's).
 * Clothes keep their own bind poses (the women's Kate_* pieces the women's lengths, the others mostly the men's): for
 * the character wearing such a body each piece's skin matrices get, per bone along the limbs, the bind-space map that
 * makes its piece of the limb (+X, up to the next joint) as long as the joint offset is in game now - worked out once
 * per piece, composed with the rough fit's maps (Fit.applyMaps), so a piece is written once a pose. Per character:
 * the same clothing model on a zombie with another body is left as it is.
 */
final class Bones {
    static final String CONFIG = "RealBodyShape_bones.txt";
    /** a chain bone's length: this many times the game's at least / at most */
    static final float MIN = 0.80f, MAX = 1.20f;
    /** a shoulder / hip joint moves this far at most (game units: about 3 cm) */
    static final float FREE = 0.0166f;
    /** game units -> cm (a 1.75 m man is 0.968 units tall) */
    static final float CM = 180.8f;
    /** a piece's limb made longer / shorter only by this much: beyond it the piece is rigged otherwise, left alone */
    static final float KMIN = 0.6f, KMAX = 1.6f;

    /** chain bones and the game's length of their offset from the parent (the clips' own; the men's bind pose) */
    private static final Map<String, Float> CHAIN = new HashMap<>();
    static {
        Object[] c = { "bip01_spine", 0.051524f, "bip01_spine1", 0.106491f, "bip01_neck", 0.130594f, "bip01_head", 0.033674f,
                "bip01_l_upperarm", 0.087086f, "bip01_r_upperarm", 0.087086f, "bip01_l_forearm", 0.137062f,
                "bip01_r_forearm", 0.137062f, "bip01_l_hand", 0.137062f, "bip01_r_hand", 0.137062f,
                "bip01_l_calf", 0.2375f, "bip01_r_calf", 0.2375f, "bip01_l_foot", 0.206841f, "bip01_r_foot", 0.206841f };
        for (int i = 0; i < c.length; i += 2) CHAIN.put((String) c[i], (Float) c[i + 1]);
    }
    private static final String[] FREE_BONES = { "bip01_l_clavicle", "bip01_r_clavicle", "bip01_l_thigh", "bip01_r_thigh" };
    /** a bone whose own piece of a limb runs along its +X to the next joint: {bone, that joint} (clothes get longer / shorter) */
    static final String[][] SEGMENTS = {
            { "bip01_l_clavicle", "bip01_l_upperarm" }, { "bip01_r_clavicle", "bip01_r_upperarm" },
            { "bip01_l_upperarm", "bip01_l_forearm" }, { "bip01_r_upperarm", "bip01_r_forearm" },
            { "bip01_l_forearm", "bip01_l_hand" }, { "bip01_r_forearm", "bip01_r_hand" },
            { "bip01_l_thigh", "bip01_l_calf" }, { "bip01_r_thigh", "bip01_r_calf" },
            { "bip01_l_calf", "bip01_l_foot" }, { "bip01_r_calf", "bip01_r_foot" },
            { "bip01_neck", "bip01_head" },
            // the trunk too (2026-11-29: a doll body's pieces, each on one bone, came apart as Height lengthened it)
            { "bip01_pelvis", "bip01_spine" }, { "bip01_spine", "bip01_spine1" }, { "bip01_spine1", "bip01_neck" } };

    static final class Info {
        int n;
        /** n * 3: each joint's move from the game's offset, in its parent's frame (0 for the others) */
        float[] delta;
        /** joint (lower case) -> the length of its offset from the parent in game now (chain bones only) */
        final Map<String, Float> length = new HashMap<>();
        /** clothing SkinningData -> height step -> its maps (bone index -> bind-space affine or null; EMPTY: nothing) */
        final Map<Object, float[][][]> maps = Collections.synchronizedMap(new WeakHashMap<>());
        String what;
    }

    private static final float[][] EMPTY = new float[0][], PIECE_LATER = new float[0][];
    private static final Info NO = new Info();

    private static volatile boolean failed, ready, female, male, tombSaid;
    private static volatile int version;
    private static long cfgMtime = -1, cfgNextCheck, liveSince;
    private static int errors, diag, oddLogs;
    static long posed, pieces;
    private static long summaryAt;

    private static Method apSkinning, sdNumBones, sdBoneAt, sdParent, mStore;
    private static Field fBoneName, fBoneOffset, fBoneIndices, fFemale, fMale, fModelMesh, fMeshSkinning;
    private static Object modelManager;
    private static final ThreadLocal<FloatBuffer> BUF = ThreadLocal.withInitial(() -> FloatBuffer.allocate(16));
    /** body SkinningData -> what it needs (NO: nothing), with the config version it was made for */
    private static final Map<Object, Object[]> infos = Collections.synchronizedMap(new WeakHashMap<>());

    private Bones() {}

    // ---------------- for Height (poses) and RBSHook (clothes) ----------------

    /** what the body of this AnimationPlayer needs, or null (most bodies: the game's lengths); never throws */
    static Info infoFor(Object player) {
        if (failed || player == null) return null;
        try {
            loadConfig();
            if (!female && !male) return null;
            if (!ready) init();
            if (failed) return null;
            Object data = apSkinning.invoke(player);
            if (data == null) return null;
            Object fem = dataOf(fFemale), man = dataOf(fMale);
            boolean isF = female && data == fem, isM = male && data == man;
            if (!isF && !isM) return null;
            // Tomb's body worn: its own rig, and its clothes fitted Tomb's way (its table, its made-for pieces) - all
            // left as they are (user, 2026-11-29: "ยกเว้นจะ fit แบบ tomb")
            PlayerFit.refresh();
            if ((isF && PlayerFit.tombFor(0)) || (isM && PlayerFit.tombFor(1))) {
                if (!tombSaid) {
                    tombSaid = true;
                    RBSHook.log("bones: Tomb's body is worn - it and its clothes keep Tomb's fit, the bone lengths are left as they are");
                }
                return null;
            }
            Object[] e = infos.get(data);
            int v = version;
            long now = System.nanoTime();
            if (e != null && (Integer) e[1] == v && (e[0] != LATER || now < (Long) e[2]))
                return e[0] instanceof Info ? (Info) e[0] : null;
            Object got;
            try {
                got = compute(data, male ? null : man, isF ? "women's" : "men's");
            } catch (Incomplete x) {
                // a skeleton still loading (a body built again on the character screen, a new character after a death:
                // the mesh holds an empty stand-in while the file loads - KeepSkeleton): nothing this time, never kept
                if (!laterSaid) {
                    laterSaid = true;
                    RBSHook.log("bones: a skeleton not loaded yet (" + x.getMessage() + ") - the game's lengths until it is");
                }
                got = LATER;
            }
            infos.put(data, new Object[]{ got == null ? NO : got, v, now + 2_000_000_000L });
            return got instanceof Info ? (Info) got : null;
        } catch (Throwable t) {
            error(t);
            return null;
        }
    }

    /** a skeleton not (fully) there yet: try again in a while, keep nothing */
    private static final class Incomplete extends Exception {
        Incomplete(String why) {
            super(why, null, false, false);
        }
    }

    private static final Object LATER = new Object();
    private static boolean laterSaid, oddSaid;

    /** pieces of characters whose body has the game's lengths: per piece, per height step (no Info then) */
    private static final Map<Object, float[][][]> plainMaps = Collections.synchronizedMap(new WeakHashMap<>());
    /** the height in steps of 1/HSTEPS (the maps per step; the joints themselves take the exact height), kept from
     *  HLO to HHI steps (x0.80 .. x1.20: every height the patch gives) in an array per piece - no boxing per pose */
    static final int HSTEPS = 500, HLO = 400, HHI = 600;

    /**
     * The maps of this piece: each limb's (and the trunk's) piece along its bone as long as the joints are in game now -
     * for a body with its own lengths (Info) and for a taller / shorter character (Height: the joints lengthened, the
     * pieces between them with them, 2026-11-29: a doll body's knees came apart at +10 %, and the skin of any body
     * stretched only at the joints). Per character, cached per piece and height step; never throws.
     */
    static float[][] lengthMaps(Object player, Object data) {
        if (data == null || failed) return null;
        Info info = infoFor(player);
        int hq = Math.round(Height.kNow(player) * HSTEPS);
        if (info == null && hq == HSTEPS) return null;
        if (!ready) init();
        if (failed) return null;
        Map<Object, float[][][]> all = info != null ? info.maps : plainMaps;
        try {
            if (hq < HLO || hq > HHI) {                       // no height the patch gives: worked out, not kept
                float[][] m = mapsOf(player, info, data, hq / (float) HSTEPS);
                return m == PIECE_LATER || m == EMPTY ? null : m;
            }
            float[][][] byH = all.get(data);
            if (byH == null) {
                byH = new float[HHI - HLO + 1][][];
                all.put(data, byH);
            }
            float[][] m = byH[hq - HLO];
            if (m == null) {
                m = mapsOf(player, info, data, hq / (float) HSTEPS);
                if (m == PIECE_LATER) return null;            // a piece still loading: nothing kept, asked again
                byH[hq - HLO] = m == null ? EMPTY : m;
                if (m != null) pieces++;
            }
            return m == EMPTY ? null : m;
        } catch (Throwable t) {
            error(t);
            return null;
        }
    }

    static void posedOne() {
        posed++;
        long now = System.nanoTime();
        if (now < summaryAt) return;
        summaryAt = now + 60_000_000_000L;
        RBSHook.log("bones: " + posed + " pose(s) with the body's own bone lengths so far, " + pieces + " clothing piece(s) fitted to them");
    }

    // ---------------- working it out ----------------

    @SuppressWarnings("unchecked")
    private static Info compute(Object data, Object ref, String what) throws Exception {
        int n = (Integer) sdNumBones.invoke(data);
        List<Object> offs = (List<Object>) fBoneOffset.get(data);
        if (n <= 0 || offs == null || offs.size() < n) throw new Incomplete("the body's");
        String[] names = names(data, n);
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = (Integer) sdParent.invoke(data, i);
        float[][] own = locals(data, n, parent);
        Map<String, float[]> game = new HashMap<>();
        if (ref != null && ref != data) {
            int rn = (Integer) sdNumBones.invoke(ref);
            List<Object> roffs = (List<Object>) fBoneOffset.get(ref);
            if (rn <= 0 || roffs == null || roffs.size() < rn) throw new Incomplete("the men's body, the reference");
            String[] rnames = names(ref, rn);
            int[] rpar = new int[rn];
            for (int i = 0; i < rn; i++) rpar[i] = (Integer) sdParent.invoke(ref, i);
            float[][] rl = locals(ref, rn, rpar);
            for (int i = 0; i < rn; i++) if (rl[i] != null) game.put(rnames[i], rl[i]);
        }
        Info info = new Info();
        info.n = n;
        info.delta = new float[n * 3];
        info.what = what;
        StringBuilder log = new StringBuilder();
        int clamped = 0;
        boolean any = false;
        for (int i = 0; i < n; i++) {
            if (parent[i] < 0 || own[i] == null) continue;
            String nm = names[i];
            float[] o = own[i];
            float lo = len(o);
            Float g = CHAIN.get(nm);
            float dx, dy, dz;
            if (g != null) {
                if (lo < 1e-4f) continue;
                float r = lo / g, rc = Math.max(MIN, Math.min(MAX, r));
                if (rc != r) clamped++;
                float d = (rc - 1f) * g;                      // along the body's own direction, from the game's length
                dx = o[0] / lo * d;
                dy = o[1] / lo * d;
                dz = o[2] / lo * d;
                info.length.put(nm, rc * g);
                if (Math.abs(rc - 1f) > 0.002f && !nm.contains("_r_"))
                    log.append(String.format(Locale.ROOT, " %s x%.2f%s", nm.substring(6), rc, rc != r ? " (limit, its own x" + String.format(Locale.ROOT, "%.2f", r) + ")" : ""));
            } else if (isFree(nm)) {
                float[] r = game.get(nm);
                if (r == null) continue;                       // no reference (the men's body is one of these too)
                dx = o[0] - r[0];
                dy = o[1] - r[1];
                dz = o[2] - r[2];
                float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d > FREE) {
                    float s = FREE / d;
                    dx *= s;
                    dy *= s;
                    dz *= s;
                    clamped++;
                }
                if (d > 0.0005f && !nm.contains("_r_"))
                    log.append(String.format(Locale.ROOT, " %s %.1f cm%s", nm.substring(6), Math.min(d, FREE) * CM, d > FREE ? " (limit)" : ""));
            } else continue;
            if (!(Float.isFinite(dx) && Float.isFinite(dy) && Float.isFinite(dz))) {   // an odd bind: this joint as the game's
                if (!oddSaid) {
                    oddSaid = true;
                    RBSHook.log("bones: " + nm + " gave no usable numbers - left at the game's length");
                }
                info.length.remove(nm);
                continue;
            }
            info.delta[i * 3] = dx;
            info.delta[i * 3 + 1] = dy;
            info.delta[i * 3 + 2] = dz;
            if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 1e-5f) any = true;
        }
        if (diag++ < 6) {
            RBSHook.log("bones: the " + what + " body keeps its own bone lengths -" + (log.length() == 0 ? " all as the game's" : log.toString())
                    + (clamped > 0 ? "; " + clamped + " joint(s) at the limit" : "")
                    + (game.isEmpty() ? "; no reference for the shoulder / hip joints (left as the game's)" : ""));
        }
        return any ? info : null;
    }

    /** per bone of this piece: the bind-space map that makes its piece of a limb as long as in game now, or null */
    @SuppressWarnings("unchecked")
    private static float[][] mapsOf(Object player, Info info, Object data, float kh) throws Exception {
        Map<String, Integer> idx = (Map<String, Integer>) fBoneIndices.get(data);
        List<Object> offs = (List<Object>) fBoneOffset.get(data);
        if (idx == null || offs == null || idx.isEmpty() || offs.isEmpty()) return PIECE_LATER;
        try {
            String path = MeshInfo.path(player, data);
            if (path != null && PlayerFit.skipped(path)) return null;    // the mod's skip list: never fitted at all
        } catch (Throwable ignored) {}
        Map<String, Integer> lower = new HashMap<>();
        for (Map.Entry<String, Integer> e : idx.entrySet()) lower.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
        boolean cv = layoutOf(offs, lower);
        float[][] maps = null;
        String odd = null;
        for (String[] s : SEGMENTS) {
            Integer b = lower.get(s[0]), c = lower.get(s[1]);
            Float target = info == null ? null : info.length.get(s[1]);
            if (b == null || c == null || b >= offs.size() || c >= offs.size()) continue;
            if (target == null && kh == 1f) continue;
            float[] ob = rows(offs.get(b), cv), oc = rows(offs.get(c), cv);
            float[] ib = Fit.inverse(ob), ic = Fit.inverse(oc);
            if (ib == null || ic == null) continue;
            // the next joint in this bone's own frame: the skeleton's units whatever the mesh's - a clothing mod's FBX
            // piece can hold vertices a hundred times smaller with the scale in its offsets (MeshSpace); measured in
            // its own space it was a hundred times too short and its sleeves were stretched metres out (2026-11-29)
            float px = ic[3], py = ic[7], pz = ic[11];
            float lx = ob[0] * px + ob[1] * py + ob[2] * pz + ob[3];
            float ly = ob[4] * px + ob[5] * py + ob[6] * pz + ob[7];
            float lz = ob[8] * px + ob[9] * py + ob[10] * pz + ob[11];
            float l = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
            if (l < 1e-4f) continue;
            float own = target == null ? 1f : target / l;     // the body's own length against this piece's
            if (!(own >= KMIN && own <= KMAX)) {              // a rig unlike the game's: this bone stays as it is
                odd = odd == null ? s[0].substring(6) + String.format(Locale.ROOT, " x%.2f", own) : odd + ", " + s[0].substring(6);
                continue;
            }
            float k = own * kh;                               // and the character's height on top (Height)
            if (Math.abs(k - 1f) < 1e-3f) continue;
            float[] scale = { k, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0 };
            float[] map = Fit.then(Fit.then(ob, scale), ib);  // to the bone's frame, longer along +X, back
            if (!finite(map)) continue;
            if (maps == null) maps = new float[offs.size()][];
            maps[b] = map;
        }
        if (odd != null && oddLogs++ < 10) {
            String what;
            try {
                what = MeshInfo.path(player, data);
            } catch (Throwable t) {
                what = null;
            }
            RBSHook.log("bones: " + (what == null ? "a piece" : what) + ": " + odd + " - a limb unlike the game's, left at its length");
        }
        return maps;
    }

    // ---------------- skeleton helpers ----------------

    private static String[] names(Object data, int n) throws Exception {
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            Object b = sdBoneAt.invoke(data, i);
            Object nm = b == null ? null : fBoneName.get(b);
            out[i] = nm == null ? "" : nm.toString().toLowerCase(Locale.ROOT);
        }
        return out;
    }

    /** each bone's bind position in its parent's frame (null for the root / a bone without a bind pose) */
    @SuppressWarnings("unchecked")
    private static float[][] locals(Object data, int n, int[] parent) throws Exception {
        List<Object> offs = (List<Object>) fBoneOffset.get(data);
        float[][] out = new float[n][];
        if (offs == null) return out;
        boolean cv = true;
        for (int i = 0; i < n && i < offs.size(); i++) {
            if (offs.get(i) == null) continue;
            float[] m = new float[16];
            read(offs.get(i), m);
            float a = Math.abs(m[3]) + Math.abs(m[7]) + Math.abs(m[11]), b = Math.abs(m[12]) + Math.abs(m[13]) + Math.abs(m[14]);
            if (Math.abs(a - b) > 1e-3f) {
                cv = a <= b;
                break;
            }
        }
        for (int i = 0; i < n; i++) {
            int a = parent[i];
            if (a < 0 || a >= offs.size() || i >= offs.size() || offs.get(i) == null || offs.get(a) == null) continue;
            float[] oa = rows(offs.get(a), cv), inv = Fit.inverse(rows(offs.get(i), cv));
            if (inv == null) continue;
            float px = inv[3], py = inv[7], pz = inv[11];               // the joint in mesh space
            out[i] = new float[]{
                    oa[0] * px + oa[1] * py + oa[2] * pz + oa[3],
                    oa[4] * px + oa[5] * py + oa[6] * pz + oa[7],
                    oa[8] * px + oa[9] * py + oa[10] * pz + oa[11] };
        }
        return out;
    }

    private static boolean layoutOf(List<Object> offs, Map<String, Integer> idx) throws Exception {
        for (String nm : new String[]{ "bip01_head", "bip01_l_foot", "bip01_r_hand" }) {
            Integer i = idx.get(nm);
            if (i == null || i >= offs.size() || offs.get(i) == null) continue;
            float[] m = new float[16];
            read(offs.get(i), m);
            float a = Math.abs(m[3]) + Math.abs(m[7]) + Math.abs(m[11]), b = Math.abs(m[12]) + Math.abs(m[13]) + Math.abs(m[14]);
            if (Math.abs(a - b) > 1e-3f) return a <= b;
        }
        return true;
    }

    /** a Matrix4f as 12 floats, rows of x' = A x + t (Fit's affine form) */
    private static float[] rows(Object matrix, boolean cv) throws Exception {
        float[] m = new float[16];
        read(matrix, m);
        return rowsOf(m, cv);
    }

    static float[] rowsOf(float[] m, boolean cv) {
        float[] r = new float[12];
        for (int row = 0; row < 3; row++) {
            for (int c = 0; c < 3; c++) r[row * 4 + c] = cv ? m[c * 4 + row] : m[row * 4 + c];
            r[row * 4 + 3] = cv ? m[12 + row] : m[row * 4 + 3];
        }
        return r;
    }

    static boolean finite(float[] a) {
        for (float x : a) if (!Float.isFinite(x)) return false;
        return true;
    }

    private static boolean isFree(String nm) {
        for (String f : FREE_BONES) if (f.equals(nm)) return true;
        return false;
    }

    private static float len(float[] v) {
        return (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    }

    private static Object dataOf(Field body) throws Exception {
        if (modelManager == null) return null;                // the game not set up yet (loading): nothing to do
        Object m = body.get(modelManager);
        Object mesh = m == null ? null : fModelMesh.get(m);
        return mesh == null ? null : fMeshSkinning.get(mesh);
    }

    private static void read(Object matrix, float[] out) throws Exception {
        FloatBuffer buf = BUF.get();
        buf.clear();
        mStore.invoke(matrix, buf);
        buf.rewind();
        buf.get(out, 0, 16);
    }

    /** an error in our part of another hook (Fit.flushPending): counted like ours, so it never fills the console */
    static void outsideError(Throwable t) {
        error(t);
    }

    private static void error(Throwable t) {
        if (++errors >= 30) {
            failed = true;
            RBSHook.warn("bones: switched off after repeated errors, bodies keep the game's bone lengths: " + t);
        } else if (errors <= 3) RBSHook.warn("bones: " + t);
    }

    // ---------------- config / setup ----------------

    private static void loadConfig() {
        long now = System.nanoTime();
        if (now < cfgNextCheck) return;
        cfgNextCheck = now + 5_000_000_000L;
        try {
            if (liveSince == 0) {
                long start = System.currentTimeMillis();
                try {
                    start = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
                } catch (Throwable ignored) {}
                liveSince = start;
            }
            Path p = Paths.get(System.getProperty("user.home"), "Zomboid", "Lua", CONFIG);
            long mt = Files.exists(p) ? Files.getLastModifiedTime(p).toMillis() : 0;
            if (mt == cfgMtime) return;
            cfgMtime = mt;
            boolean f = false, m = false, keep = false;
            if (mt > 0) {
                for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                    int eq = line.indexOf('=');
                    if (eq < 0 || line.trim().startsWith("#")) continue;
                    String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
                    boolean on = v.equals("1") || v.equalsIgnoreCase("true");
                    if (k.equals("female")) f = on;
                    else if (k.equals("male")) m = on;
                    else if (k.equals("keep")) keep = on;
                }
            }
            boolean fresh = mt > 0 && (keep || mt + 5000 >= liveSince);
            boolean was = female || male;
            female = fresh && f;
            male = fresh && m;
            version++;
            if (female || male || was)
                RBSHook.log("bones: " + (female || male ? (female ? "women's" : "") + (female && male ? " and " : "") + (male ? "men's" : "")
                        + " body with its own bone lengths" : "bodies keep the game's bone lengths")
                        + (mt > 0 && !fresh && (f || m) ? " (" + CONFIG + " is from before this session: the mod that wrote it is off)" : ""));
        } catch (Exception e) {
            RBSHook.warn("bones config: " + e);
        }
    }

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            if (!RBSHook.ensureInit()) throw new IllegalStateException("RBSHook not ready");
            ClassLoader cl = Bones.class.getClassLoader();
            Class<?> ap = Class.forName("zombie.core.skinnedmodel.animation.AnimationPlayer", false, cl);
            Class<?> sd = Class.forName("zombie.core.skinnedmodel.model.SkinningData", false, cl);
            Class<?> sb = Class.forName("zombie.core.skinnedmodel.model.SkinningBone", false, cl);
            Class<?> model = Class.forName("zombie.core.skinnedmodel.model.Model", false, cl);
            Class<?> mesh = Class.forName("zombie.core.skinnedmodel.model.ModelMesh", false, cl);
            Class<?> mm = Class.forName("zombie.core.skinnedmodel.ModelManager", false, cl);
            Class<?> m4 = Class.forName("org.lwjgl.util.vector.Matrix4f", false, cl);
            apSkinning = ap.getMethod("getSkinningData");
            sdNumBones = sd.getMethod("numBones");
            sdBoneAt = sd.getMethod("getBoneAt", int.class);
            sdParent = sd.getMethod("getParentBoneIdx", int.class);
            fBoneName = sb.getField("name");
            fBoneOffset = sd.getField("boneOffset");
            fBoneIndices = sd.getField("boneIndices");
            fModelMesh = model.getField("mesh");
            fMeshSkinning = mesh.getField("skinningData");
            modelManager = mm.getField("instance").get(null);
            fFemale = mm.getField("femaleModel");
            fMale = mm.getField("maleModel");
            mStore = m4.getMethod("store", FloatBuffer.class);
            ready = true;
            RBSHook.log("bones ready - a body with its own bone lengths keeps them (joints from its bind pose, clothes along the limbs)");
        } catch (Throwable t) {
            failed = true;
            RBSHook.warn("bones init failed, bodies keep the game's bone lengths: " + t);
        }
    }
}
