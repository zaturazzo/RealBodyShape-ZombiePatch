package rbs;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.WeakHashMap;

/**
 * Tails of bodies worn as clothes. Anthro Survivors' fur bodies (2026-12-04, Blender check of all 18): the wolf, fox,
 * cat, marten, racoon and rat tails (48-75 cm, hanging 13-39 degrees back from straight down) are skinned to the
 * skirt's back bones Bip01_DressBack and DressBack02, which the game swings with the legs; the deer's and rabbit's short
 * tails are on the pelvis (left as they are).
 *
 * Such a piece gets a swing of those two bones in its own bind pose, on top of what the game does with them:
 * - a lag on the character's movement, turns and the hips' own sway (a damped spring for the root, a second one for
 *   the tip after it: the tip whips), streaming back when running, a flick when hit or knocked down;
 * - players and other living people: a wag now and then (dogs and foxes fast, cats a slow swish, the others between),
 *   less while walking, hardly any while running; zombies' tails only hang and swing.
 *
 * The angles are worked out per character after each fresh pose (update, from RBSHook.afterUpdateSkinTransforms); the
 * maps per mesh when it is drawn (withTail, from afterSkinTransforms), taken after the piece's own maps (Fit.pending).
 * Only pieces that hide the whole body (PlayerFit.bodySuit) and reach well behind the hips are touched: a real skirt's
 * back bones are left to the game. (The reach needs the mesh's bounding box, which the game fills for .x models only:
 * a skinned FBX piece - the fur bodies - counts when it has points on the skirt's back bone; in game 2026-12-04 the
 * wolf's tail never got going while the box was required.)
 * On while the add-on Real Body Shape - Anthro Survivors Body is in the mod list (AddOns) and the soft body physics is.
 */
final class Tail {
    /** a piece counts as tailed when it reaches this many torso lengths (pelvis to neck) behind the pelvis: the fur
     *  tails reach 0.7-1.2, a body's buttocks about 0.35 */
    static final float REACH_MIN = 0.6f;
    /** how far below its root a tail's tip hangs, in torso lengths (the fur tails: 46-68 cm, about 1.1 torso), for the
     *  side swing's plane (a tail hanging down swings about the forward axis, one held back about the vertical) */
    static final float TAIL_DROP = 1.1f;
    /** a piece without a bounding box (skinned FBX): its tail taken to hang this far back from down (the fur tails:
     *  13-39 degrees) */
    static final float NO_BOX_DEG = 25f;
    /** the tail's lever (m): a movement of the hips of 1 m/s swings it by about 1 / ELL rad/s */
    static final float ELL = 0.35f;
    /** how much of the hips' speed change, sideways / forward / up, and of the turn's, goes into the tail */
    static final float LAT = 0.8f, FWD = 0.7f, UPK = 0.5f, TURN = 0.6f;
    /** the tail's angle from straight down that the forward / up pushes work on (rad) */
    static final float ALPHA = 0.45f;
    /** a living tail: the root's spring and the tip's (Hz, damping ratio), the tip's pull from the root's swing */
    static final float F1 = 1.6f, Z1 = 0.30f, F2 = 3.0f, Z2 = 0.32f, C2 = 0.7f;
    /** a zombie's: limp, swings longer */
    static final float F1_Z = 1.2f, Z1_Z = 0.20f, F2_Z = 2.4f, Z2_Z = 0.25f;
    /** running: the tail lifts back by this much (rad) per m/s over STREAM_FROM, up to STREAM_MAX */
    static final float STREAM = 0.18f, STREAM_FROM = 1.5f, STREAM_MAX = 0.6f;
    /** limits (rad): the root's swing and lift, the tip's (on top of the root's) */
    static final float MAX_SWING = 0.9f, MAX_LIFT = 1.2f, MIN_LIFT = -0.45f, MAX_TIP = 0.6f;
    /** kicks (rad/s): a hit, falling over */
    static final float HIT_KICK = 3f, FALL_KICK = 3f;
    /** the wag by kind (dog-like, cat, other): amplitude (rad), frequency (Hz), the lift while wagging (rad) */
    static final float[] WAG_AMP = { 0.38f, 0.30f, 0.28f }, WAG_FREQ = { 2.4f, 0.7f, 1.4f }, WAG_LIFT = { 0.35f, 0.10f, 0.20f };
    /** a wag lasts this long (s), then a rest this long (s), by kind */
    static final float[][] WAG_FOR = { { 1.5f, 4f }, { 2f, 5f }, { 1.5f, 4f } }, REST_FOR = { { 3f, 9f }, { 4f, 12f }, { 3f, 10f } };
    /** always: a slow small sway (rad, Hz), the tail is alive */
    static final float CALM_AMP = 0.05f, CALM_FREQ = 0.35f;
    static final float SPEED_SMOOTH = 0.05f, MAX_KICK = 1.5f, MAX_TURN_KICK = 6f;
    /** angles older than this (a corpse, a preview no longer drawn) are not used: the tail at rest */
    static final long STALE = 500_000_000L, SEEN = 2_000_000_000L;
    static final int CANINE = 0, CAT = 1, OTHER = 2;
    /** what the character does (Tail.behaviour; zombies: MOVE): standing with nothing to do, moving, aiming (with any
     *  weapon), eating or drinking, sitting / lying / asleep, another action */
    static final int IDLE = 0, MOVE = 1, AIM = 2, EAT = 3, REST = 4, BUSY = 5;
    static final String[] MODE_NAMES = { "standing", "moving", "aiming", "eating", "resting", "busy" };
    /** the root's lift (rad, + up / back) by mode and kind (dog-like, cat, other), from how the animals hold them:
     *  alert / ready to fight a dog or fox holds it high and stiff, a stalking cat low and straight, the others raise it
     *  a little; eating it hangs low and still; resting low and limp (user 2026-12-04: "ตอนเล็งยกหางสูง", fighting,
     *  eating as real animals do) */
    static final float[][] POSE_LIFT = { { 0f, 0f, 0f }, { 0f, 0f, 0f }, { 0.95f, -0.15f, 0.55f }, { -0.15f, -0.2f, -0.15f },
            { -0.25f, -0.25f, -0.25f }, { 0f, 0f, 0f } };
    /** the root's spring by mode: frequency x, damping (stiff when aiming, calm otherwise) */
    static final float[] POSE_STIFF = { 1f, 1f, 1.6f, 1.2f, 1f, 1f }, POSE_DAMP = { 0.30f, 0.45f, 0.6f, 0.5f, 0.5f, 0.45f };
    /** a pose eases in over this (s) */
    static final float POSE_EASE = 0.3f;
    /** standing still: under this speed (m/s) and turn (rad/s), for this long (s) before the tail may wag; the first
     *  wag then starts within WAG_START (s); the wag and the calm sway open over GATE_UP, close over GATE_DOWN (s) */
    static final float STILL_SPEED = 0.25f, STILL_TURN = 0.8f, IDLE_AFTER = 1.0f, GATE_UP = 0.5f, GATE_DOWN = 0.12f;
    static final float[] WAG_START = { 0.2f, 1.5f };
    /** after a hit a living tail is tucked this low (rad) this long (s) */
    static final float HURT_TUCK = -0.35f, HURT_FOR = 1.2f;

    static final class Info {
        int root, tip = -1, kind;
        float[] p1, p2, d, left, down, back;
        String path;
    }

    static final class State {
        volatile float[] out;
        volatile long outAt, seenAt;
        volatile int kind = OTHER;
        final Motion mo = new Motion();
        boolean started, hit, floor;
        long t;
        double wx, wy;
        float wz, vx, vy, vz, h, om, dtS;
    }

    private static final Object NONE = new Object();
    /** SkinningData -> {Info or NONE, Long retry at} */
    private static final Map<Object, Object[]> infos = Collections.synchronizedMap(new WeakHashMap<>());
    /** AnimationPlayer -> State */
    private static final Map<Object, State> states = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<String> said = Collections.synchronizedSet(new HashSet<>());
    private static volatile boolean failed;
    private static int errors, logs;
    private static long summaryAt;
    private static float maxSwing;

    private Tail() {}

    // ---------------- per mesh: the maps ----------------

    /** extra (maps the piece takes after its own, or null) joined with this piece's tail swing, when it has a tail */
    static float[][] withTail(Object player, Object data, float[][] extra) {
        if (failed || player == null || data == null || !Jiggle.enabled || Jiggle.tailPct <= 0f || !Jiggle.ready || Jiggle.failed
                || !AddOns.anthro()) return extra;
        try {
            Info in = infoFor(player, data);
            if (in == null) return extra;
            long now = System.nanoTime();
            State s = states.get(player);
            if (s == null) {
                s = new State();
                states.put(player, s);
            }
            s.seenAt = now;
            s.kind = in.kind;
            float[] a = s.out;
            if (a == null || now - s.outAt > STALE) return extra;
            float[][] m = maps(in, a, data);
            return extra == null ? m : Fit.joined(extra, m);
        } catch (Throwable e) {
            fail(e);
            return extra;
        }
    }

    private static Info infoFor(Object player, Object data) throws Exception {
        long now = System.nanoTime();
        Object[] e = infos.get(data);
        if (e != null && (e[0] instanceof Info || now < (Long) e[1])) return e[0] instanceof Info ? (Info) e[0] : null;
        String path = MeshInfo.path(player, data);
        Object r = NONE;
        long retry = now + 30_000_000_000L;
        if (path == null) retry = now + 1_000_000_000L;
        else if (PlayerFit.bodySuit(path)) {
            // the box: the game fills it for .x models only, never for skinned FBX ones (the fur bodies): then the
            // skirt's back bone carrying points of the piece is taken as its tail (describe)
            Info in = describe(data, path, MeshInfo.box(player, data));
            if (in != null) r = in;
        }
        infos.put(data, new Object[]{ r, retry });
        return r instanceof Info ? (Info) r : null;
    }

    @SuppressWarnings("unchecked")
    private static Info describe(Object data, String path, float[] box) throws Exception {
        int n = (Integer) Jiggle.sdNumBones.invoke(data);
        int root = -1, tip = -1, la = -1, ra = -1;
        for (int i = 0; i < n; i++) {
            Object b = Jiggle.sdBoneAt.invoke(data, i);
            Object nm = b == null ? null : Jiggle.fBoneName.get(b);
            String s = nm == null ? "" : nm.toString().toLowerCase(Locale.ROOT);
            if (s.endsWith("_dressback")) root = i;
            else if (s.endsWith("_dressback02")) tip = i;
            else if (s.endsWith("_l_upperarm")) la = i;
            else if (s.endsWith("_r_upperarm")) ra = i;
        }
        float[] fr = Jiggle.frameOf(data);
        List<Object> offsets = (List<Object>) Jiggle.fBoneOffset.get(data);
        if (root < 0 || fr == null || offsets == null) return none(path, "no skirt back bones / bind pose");
        float[] p1 = Jiggle.bindPos(offsets, root);
        if (p1 == null) return none(path, "nothing on the skirt's back bone");
        float[] P = { fr[0], fr[1], fr[2] }, fw = { fr[4], fr[5], fr[6] }, up = { fr[7], fr[8], fr[9] };
        float L = fr[3];
        float[] back = { -fw[0], -fw[1], -fw[2] }, down = { -up[0], -up[1], -up[2] };
        float reach = Float.NaN;                               // NaN: no box
        if (box != null) {
            reach = -Float.MAX_VALUE;
            for (int c = 0; c < 8; c++) {
                float[] q = { box[(c & 1) == 0 ? 0 : 3], box[(c & 2) == 0 ? 1 : 4], box[(c & 4) == 0 ? 2 : 5] };
                reach = Math.max(reach, dot(sub(q, P), back));
            }
            if (reach < REACH_MIN * L) return none(path, String.format(Locale.ROOT, "reaches %.2f torso behind the hips (a tail: %.2f)", reach / L, REACH_MIN));
        }
        // left: from the upper arms (a mesh mirrored in its own space keeps its true left), else forward x up
        float[] left = null;
        float[] pa = la < 0 ? null : Jiggle.bindPos(offsets, la), pb = ra < 0 ? null : Jiggle.bindPos(offsets, ra);
        if (pa != null && pb != null) left = sub(pa, pb);
        if (left == null || len(left) < 1e-6f) left = cross(fw, up);
        left = ortho(left, up, fw);
        if (left == null) return none(path, "no left-right");
        // the tail's direction from its root: back to the reach, down about TAIL_DROP torso lengths
        float dn = TAIL_DROP * L;
        float b = box != null ? Math.max(0f, reach - dot(sub(p1, P), back)) : dn * (float) Math.tan(Math.toRadians(NO_BOX_DEG));
        float[] d = norm(new float[]{ back[0] * b + down[0] * dn, back[1] * b + down[1] * dn, back[2] * b + down[2] * dn });
        Info in = new Info();
        in.root = root;
        in.p1 = p1;
        in.p2 = tip < 0 ? null : Jiggle.bindPos(offsets, tip);
        in.tip = in.p2 == null ? -1 : tip;
        in.d = d;
        in.left = left;
        in.down = down;
        in.back = back;
        in.path = path;
        String p = path.toLowerCase(Locale.ROOT);
        in.kind = p.contains("cat") ? CAT : p.contains("wolf") || p.contains("fox") || p.contains("dog") || p.contains("jackal")
                || p.contains("coyote") ? CANINE : OTHER;
        if (said.add(path)) RBSHook.log(String.format(Locale.ROOT,
                "tail: %s - its tail sways%s (bones %s, %s, hangs %.0f deg back from down, %s)",
                path, in.tip < 0 ? " (one bone)" : "", in.tip < 0 ? "DressBack" : "DressBack + DressBack02",
                box != null ? String.format(Locale.ROOT, "reaches %.2f torso behind the hips", reach / L) : "no bounding box (FBX): taken as a tail",
                Math.toDegrees(Math.atan2(b, dn)), in.kind == CANINE ? "wags fast" : in.kind == CAT ? "a slow swish" : "wags"));
        return in;
    }

    private static Info none(String path, String why) {
        if (logs < 20 && said.add(path)) {
            logs++;
            RBSHook.log("tail: " + path + " - hides the whole body, no tail to sway (" + why + ")");
        }
        return null;
    }

    /** the root's swing about its joint, the tip's (root's then its own about its joint), in the piece's bind pose; a
     *  piece the rough fit moves gets them about its moved joints (own . tail . own^-1: after own, as if before it) */
    private static float[][] maps(Info in, float[] a, Object data) {
        float[] m1 = about(in.p1, rot(in, a[0], a[1]));
        float[] m2 = in.tip < 0 ? null : Fit.then(about(in.p2, rot(in, a[2], a[3])), m1);
        int size = Math.max(in.root, in.tip) + 1;
        float[][] out = new float[size][];
        out[in.root] = conj(m1, PlayerFit.cachedMap(data, in.root));
        if (m2 != null) out[in.tip] = conj(m2, PlayerFit.cachedMap(data, in.tip));
        return out;
    }

    private static float[] conj(float[] m, float[] own) {
        if (own == null) return m;
        float[] inv = Fit.inverse(own);
        return inv == null ? m : Fit.then(Fit.then(inv, m), own);
    }

    /** the side swing (in the plane of the tail and the left, + to the left), then the lift (down toward back, + up) */
    private static float[] rot(Info in, float swing, float lift) {
        return mul3(plane(in.down, in.back, lift), plane(in.d, in.left, swing));
    }

    /** a rotation by t in the plane of orthonormal a, b (a toward b): right in any handedness of the mesh's space */
    static float[] plane(float[] a, float[] b, float t) {
        float c = (float) Math.cos(t) - 1f, s = (float) Math.sin(t);
        float[] r = new float[9];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                r[i * 3 + j] = (i == j ? 1f : 0f) + c * (a[i] * a[j] + b[i] * b[j]) + s * (b[i] * a[j] - a[i] * b[j]);
            }
        }
        return r;
    }

    private static float[] mul3(float[] x, float[] y) {
        float[] r = new float[9];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) r[i * 3 + j] = x[i * 3] * y[j] + x[i * 3 + 1] * y[3 + j] + x[i * 3 + 2] * y[6 + j];
        }
        return r;
    }

    /** x -> p + R (x - p) as the 12-float affine (rows of 3x3 | translation) */
    static float[] about(float[] p, float[] R) {
        float[] m = new float[12];
        for (int i = 0; i < 3; i++) {
            m[i * 4] = R[i * 3];
            m[i * 4 + 1] = R[i * 3 + 1];
            m[i * 4 + 2] = R[i * 3 + 2];
            m[i * 4 + 3] = p[i] - (R[i * 3] * p[0] + R[i * 3 + 1] * p[1] + R[i * 3 + 2] * p[2]);
        }
        return m;
    }

    // ---------------- per character: the angles ----------------

    static void update(Object player) {
        if (failed || player == null) return;
        State s = states.get(player);
        if (s == null) return;
        long now = System.nanoTime();
        if (now - s.seenAt > SEEN || !Jiggle.enabled || Jiggle.tailPct <= 0f || !Jiggle.ready || Jiggle.failed || !AddOns.anthro()) {
            s.started = false;
            s.out = null;
            return;
        }
        try {
            step(s, player, now);
        } catch (Throwable e) {
            fail(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void step(State s, Object player, long now) throws Exception {
        Object chr = Jiggle.apCharacter.invoke(player);
        Object data = Jiggle.apSkinning.invoke(player);
        float[] fr = data == null ? null : Jiggle.frameOf(data);
        if (fr == null) return;
        int pel = (int) fr[10];
        if (pel < 0 || pel >= (Integer) Jiggle.apCount.invoke(player)) return;
        List<Object> offs = (List<Object>) Jiggle.fBoneOffset.get(data);
        Object pm = Jiggle.apModelAt.invoke(player, pel);
        if (offs == null || pel >= offs.size() || pm == null) return;
        float[] m = M.get(), o = O.get();
        Jiggle.read(pm, m);
        Jiggle.read(offs.get(pel), o);
        boolean cm = cv(m), co = cv(o);
        float[] P = { fr[0], fr[1], fr[2] }, fw = { fr[4], fr[5], fr[6] }, up = { fr[7], fr[8], fr[9] };
        float[] left = cross(fw, up);                          // the skeleton's: forward = up x left
        float[] tm = xf(m, cm, xf(o, co, P, 1f), 1f);           // the hips now (animation included), model space
        float[] pf = xf(m, cm, xf(o, co, fw, 0f), 0f);          // where the hips face now
        float k = Hair.TORSO_M / fr[3];
        float lf = dot(tm, fw) * k, ll = dot(tm, left) * k, lu = dot(tm, up) * k;
        float hips = (float) Math.atan2(dot(pf, left), dot(pf, fw));   // + turned left in the animation
        float fx = 1f, fy = 0f;
        double px = 0, py = 0;
        boolean zombie = false;
        if (chr != null) {
            zombie = RBSHook.isLiveZombie(chr);
            Object fwd = Jiggle.chrForward.invoke(chr);
            fx = fwd == null ? 1f : ((Number) Jiggle.v2X.invoke(fwd)).floatValue();
            fy = fwd == null ? 0f : ((Number) Jiggle.v2Y.invoke(fwd)).floatValue();
            float fl = (float) Math.sqrt(fx * fx + fy * fy);
            if (fl < 1e-4f) return;
            fx /= fl;
            fy /= fl;
            px = ((Number) Jiggle.chrX.invoke(chr)).doubleValue();
            py = ((Number) Jiggle.chrY.invoke(chr)).doubleValue();
            double[] pl = Place.at(chr, px, py, fx, fy, now);
            px = pl[0];
            py = pl[1];
            fx = (float) pl[2];
            fy = (float) pl[3];
        }
        // the world's left of the facing is (fy, -fx) (HeadLook.YAW_SIGN): turning left lowers atan2
        double wx = px + fx * lf + fy * ll, wy = py + fy * lf - fx * ll;
        float wz = lu;
        float h = -(float) Math.atan2(fy, fx) + hips;
        float dt = s.started ? (now - s.t) / 1e9f : 0f;
        Motion mo = s.mo;
        mo.kind = s.kind;
        mo.zombie = zombie;
        if (!s.started || dt <= 0f || dt > 0.25f || Math.abs(wx - s.wx) + Math.abs(wy - s.wy) > 2.0) {
            s.started = true;
            s.t = now;
            s.wx = wx;
            s.wy = wy;
            s.wz = wz;
            s.vx = s.vy = s.vz = 0f;
            s.h = h;
            s.om = 0f;
            s.dtS = 0f;
            mo.reset(System.identityHashCode(player));
            s.hit = chr != null && (Boolean) Jiggle.chrHasHit.invoke(chr);
            s.floor = chr != null && (Boolean) Jiggle.chrOnFloor.invoke(chr);
            publish(s, now);
            return;
        }
        if (dt < 0.004f) return;                                // several updates in one frame
        s.dtS = s.dtS <= 0f ? dt : s.dtS + (dt - s.dtS) * 0.1f;
        dt = Math.max(0.005f, Math.min(0.1f, s.dtS));
        float q = 1f - (float) Math.exp(-dt / SPEED_SMOOTH);
        float rx = (float) ((wx - s.wx) / dt), ry = (float) ((wy - s.wy) / dt), rz = (wz - s.wz) / dt;
        float vx = s.vx + (rx - s.vx) * q, vy = s.vy + (ry - s.vy) * q, vz = s.vz + (rz - s.vz) * q;
        float dx = clamp(vx - s.vx, MAX_KICK), dy = clamp(vy - s.vy, MAX_KICK), dz = clamp(vz - s.vz, MAX_KICK);
        float dF = dx * fx + dy * fy, dL = dx * fy - dy * fx;
        float vF = vx * fx + vy * fy, speed = (float) Math.sqrt(vx * vx + vy * vy);
        float dh = wrap(h - s.h);
        float om = s.om + (dh / dt - s.om) * q;
        float dOm = clamp(om - s.om, MAX_TURN_KICK);
        if (chr != null) {
            boolean hit = (Boolean) Jiggle.chrHasHit.invoke(chr), floor = (Boolean) Jiggle.chrOnFloor.invoke(chr);
            if (hit && !s.hit) mo.kick(((Boolean) Jiggle.chrHitBehind.invoke(chr) ? -1f : 1f) * HIT_KICK);
            if (floor && !s.floor) mo.fall(FALL_KICK);
            s.hit = hit;
            s.floor = floor;
        }
        mo.mode = chr == null || zombie ? IDLE : behaviour(chr);
        mo.step(dt, dF, dL, dz, dOm, vF, speed, om);
        s.t = now;
        s.wx = wx;
        s.wy = wy;
        s.wz = wz;
        s.vx = vx;
        s.vy = vy;
        s.vz = vz;
        s.h = h;
        s.om = om;
        publish(s, now);
    }

    // ---------------- what the character does ----------------

    private static final Map<String, java.lang.reflect.Method> METHODS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> MISSING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final boolean[] modeSaid = new boolean[MODE_NAMES.length];

    /** the mode of a living character now (Motion): IsoGameCharacter's isAsleep / isSitOnGround / isSittingOnFurniture
     *  / isAiming, its first timed action's Lua type (getCharacterActions, LuaTimedActionNew.getMetaType) */
    static int behaviour(Object chr) {
        int m = IDLE;
        if (flag(chr, "isAsleep") || flag(chr, "isSitOnGround") || flag(chr, "isSittingOnFurniture")) m = REST;
        else if (flag(chr, "isAiming")) m = AIM;
        else {
            String a = action(chr);
            if (a != null) {
                m = a.contains("Eat") || a.contains("Drink") || a.contains("TakeWater") ? EAT
                        : a.contains("ISRestAction") || a.contains("SitOnGround") ? REST : BUSY;
            }
        }
        if (!modeSaid[m]) {
            modeSaid[m] = true;
            RBSHook.log("tail: first seen " + MODE_NAMES[m] + (m == BUSY || m == EAT || m == REST ? " (" + action(chr) + ")" : "")
                    + " - its pose: lift " + Arrays.toString(POSE_LIFT[m]) + " rad (dog-like, cat, other)"
                    + (m == IDLE ? ", wags after standing still " + IDLE_AFTER + " s" : ", no wag"));
        }
        return m;
    }

    private static String action(Object chr) {
        Object st = call(chr, "getCharacterActions");
        if (!(st instanceof List)) return null;
        Object a;
        try {
            List<?> l = (List<?>) st;
            if (l.isEmpty()) return null;
            a = l.get(0);
        } catch (RuntimeException e) {
            return null;                                       // emptied meanwhile
        }
        if (a == null) return null;
        Object t = call(a, "getMetaType");
        return t != null ? t.toString() : a.getClass().getSimpleName();
    }

    private static boolean flag(Object o, String name) {
        return Boolean.TRUE.equals(call(o, name));
    }

    private static Object call(Object o, String name) {
        String k = o.getClass().getName() + "#" + name;
        java.lang.reflect.Method m = METHODS.get(k);
        if (m == null) {
            if (MISSING.contains(k)) return null;
            try {
                m = o.getClass().getMethod(name);
                METHODS.put(k, m);
            } catch (NoSuchMethodException e) {
                MISSING.add(k);
                return null;
            }
        }
        try {
            return m.invoke(o);
        } catch (Throwable e) {
            return null;
        }
    }

    private static void publish(State s, long now) {
        float[] a = s.mo.angles(Math.min(2f, Jiggle.tailPct));
        s.out = a;
        s.outAt = now;
        float sw = Math.abs(a[0]) + Math.abs(a[2]);
        if (sw > maxSwing) maxSwing = sw;
        if (now >= summaryAt) {
            summaryAt = now + 60_000_000_000L;
            RBSHook.log(String.format(Locale.ROOT, "tail: %d character(s) with a tail tracked, largest swing so far %.0f deg",
                    states.size(), Math.toDegrees(maxSwing)));
        }
    }

    private static void fail(Throwable e) {
        if (++errors >= 30) {
            failed = true;
            RBSHook.warn("tail sway switched off after repeated errors: " + e);
        } else if (errors <= 3) RBSHook.warn("tail sway: " + e);
    }

    // ---------------- the motion (no game objects: tried offline) ----------------

    /** the root's swing and lift (rad, rates), the tip's on top of them, the wag, and the pose of what the character
     *  does (mode) */
    static final class Motion {
        float s1, vs1, l1, vl1, s2, vs2, l2, vl2;
        float wag, wagRate, wagAmp, wagTo, wagFreq = 1f, wagPh, calmPh, clock, wagUntil, wagNext;
        float stillFor, gate, pose, hurt;
        boolean wagging, zombie;
        int kind = OTHER, mode = IDLE;
        long rng = 1;

        void reset(int seed) {
            s1 = vs1 = l1 = vl1 = s2 = vs2 = l2 = vl2 = 0f;
            wagAmp = wagTo = 0f;
            wagging = false;
            clock = 0f;
            stillFor = gate = pose = hurt = 0f;
            rng = 0x9E3779B97F4A7C15L ^ seed;
            wagPh = rnd() * 6.283f;
            calmPh = rnd() * 6.283f;
            wagNext = IDLE_AFTER + between(WAG_START);
            wag = wagRate = 0f;                                 // the gate starts closed: no calm sway yet either
        }

        float rnd() {
            rng ^= rng << 13;
            rng ^= rng >>> 7;
            rng ^= rng << 17;
            return (rng >>> 40) / (float) (1L << 24);
        }

        float between(float[] r) {
            return r[0] + (r[1] - r[0]) * rnd();
        }

        /** a hit: the tail flicks, then a living one is tucked low a moment (pain) */
        void kick(float k) {
            vs1 += (rnd() < 0.5f ? -1f : 1f) * Math.abs(k) * 0.6f;
            vl1 += Math.abs(k) * (k > 0 ? 1f : 0.6f);           // from the front the tail flicks up more
            if (!zombie) hurt = HURT_FOR;
        }

        void fall(float k) {
            vl1 += k;
            vs1 += (rnd() - 0.5f) * k;
        }

        /** dt (s); the hips' speed change forward / left / up (m/s) and the turn's (rad/s) this step; forward speed,
         *  speed (m/s) and the turn now (rad/s) */
        void step(float dt, float dF, float dL, float dU, float dOm, float vF, float speed, float turn) {
            clock += dt;
            boolean alive = !zombie;
            int md = alive ? mode : MOVE;
            // the pushes: the tail keeps its old speed (lags) - left when turning left, right when the hips go left,
            // back (up) when they speed forward, down when they rise
            float pushS = TURN * dOm - LAT * dL / ELL;
            float pushL = (FWD * dF * (float) Math.cos(ALPHA) - UPK * dU * (float) Math.sin(ALPHA)) / ELL;
            vs1 += pushS;
            vl1 += pushL;
            // the wag: only standing still with nothing to do (user 2026-12-04: walking, running, aiming, any action -
            // the tail does not wag; it starts a moment after the character stands still), in bursts
            boolean still = alive && md == IDLE && speed < STILL_SPEED && Math.abs(turn) < STILL_TURN;
            stillFor = still ? stillFor + dt : 0f;
            boolean idle = stillFor >= IDLE_AFTER;
            gate += ((idle ? 1f : 0f) - gate) * (1f - (float) Math.exp(-dt / (idle ? GATE_UP : GATE_DOWN)));
            if (idle) {
                if (!wagging && clock >= wagNext) {
                    wagging = true;
                    wagUntil = clock + between(WAG_FOR[kind]);
                    wagTo = WAG_AMP[kind] * (0.7f + 0.3f * rnd());
                    wagFreq = WAG_FREQ[kind] * (0.85f + 0.3f * rnd());
                } else if (wagging && clock >= wagUntil) {
                    wagging = false;
                    wagNext = clock + between(REST_FOR[kind]);
                }
            } else {
                wagging = false;
                wagNext = clock + between(WAG_START);   // standing still IDLE_AFTER again: a wag soon after
            }
            float target = wagging ? wagTo : 0f;
            wagAmp += (target - wagAmp) * (1f - (float) Math.exp(-dt / (target > wagAmp ? 0.35f : 0.12f)));
            wagPh = (wagPh + 6.2832f * wagFreq * dt) % 6.2832f;
            calmPh = (calmPh + 6.2832f * CALM_FREQ * dt) % 6.2832f;
            float wagNow = gate * (wagAmp * (float) Math.sin(wagPh) + CALM_AMP * (float) Math.sin(calmPh));
            float wagRateNow = (wagNow - wag) / dt;
            // where the root rests: the pose of what the character does (eased in), lifted when running (streaming)
            // and while wagging, tucked a moment after a hit
            pose += (POSE_LIFT[md][kind] - pose) * (1f - (float) Math.exp(-dt / POSE_EASE));
            hurt = Math.max(0f, hurt - dt);
            float rest = pose + Math.min(STREAM_MAX, STREAM * Math.max(0f, vF - STREAM_FROM))
                    + (WAG_AMP[kind] > 0f ? WAG_LIFT[kind] * gate * wagAmp / WAG_AMP[kind] : 0f)
                    + (hurt > 0f ? HURT_TUCK : 0f);
            float f1 = (zombie ? F1_Z : F1) * POSE_STIFF[md], z1 = zombie ? Z1_Z : POSE_DAMP[md];
            float f2 = zombie ? F2_Z : F2, z2 = zombie ? Z2_Z : Z2;
            float w1 = 6.2832f * f1, w2 = 6.2832f * f2;
            // the tip lags every change of the root's swing (the pushes, the wag, the root's spring): its own angle on
            // top of the root's goes the other way first, then whips after it
            vs2 -= C2 * (pushS + (wagRateNow - wagRate));
            vl2 -= C2 * pushL;
            int n = Math.max(1, (int) Math.ceil(dt / (1f / 240f)));
            float hh = dt / n;
            for (int i = 0; i < n; i++) {
                float a1 = (-w1 * w1 * s1 - 2f * z1 * w1 * vs1) * hh, b1 = (-w1 * w1 * (l1 - rest) - 2f * z1 * w1 * vl1) * hh;
                vs1 += a1;
                vl1 += b1;
                vs2 += (-w2 * w2 * s2 - 2f * z2 * w2 * vs2) * hh - C2 * a1;
                vl2 += (-w2 * w2 * l2 - 2f * z2 * w2 * vl2) * hh - C2 * b1;
                s1 += vs1 * hh;
                l1 += vl1 * hh;
                s2 += vs2 * hh;
                l2 += vl2 * hh;
            }
            s1 = bound(s1, MAX_SWING);
            l1 = Math.max(MIN_LIFT, Math.min(MAX_LIFT, l1));
            s2 = bound(s2, MAX_TIP);
            l2 = bound(l2, MAX_TIP);
            wag = wagNow;
            wagRate = wagRateNow;
        }

        /** {root swing, root lift, tip swing, tip lift} (rad), scaled */
        float[] angles(float g) {
            return new float[]{ bound(s1 + wag, MAX_SWING) * g, l1 * g, s2 * g, l2 * g };
        }

        private static float bound(float v, float max) {
            return Math.max(-max, Math.min(max, v));
        }
    }

    // ---------------- small maths ----------------

    private static final ThreadLocal<float[]> M = ThreadLocal.withInitial(() -> new float[16]);
    private static final ThreadLocal<float[]> O = ThreadLocal.withInitial(() -> new float[16]);

    private static boolean cv(float[] m) {
        return Math.abs(m[3]) + Math.abs(m[7]) + Math.abs(m[11]) <= Math.abs(m[12]) + Math.abs(m[13]) + Math.abs(m[14]);
    }

    private static float[] xf(float[] m, boolean cv, float[] p, float w) {
        if (cv) return new float[]{ m[0] * p[0] + m[4] * p[1] + m[8] * p[2] + m[12] * w,
                m[1] * p[0] + m[5] * p[1] + m[9] * p[2] + m[13] * w,
                m[2] * p[0] + m[6] * p[1] + m[10] * p[2] + m[14] * w };
        return new float[]{ m[0] * p[0] + m[1] * p[1] + m[2] * p[2] + m[3] * w,
                m[4] * p[0] + m[5] * p[1] + m[6] * p[2] + m[7] * w,
                m[8] * p[0] + m[9] * p[1] + m[10] * p[2] + m[11] * w };
    }

    private static float wrap(float a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a < -Math.PI) a += 2 * Math.PI;
        return a;
    }

    private static float clamp(float v, float max) {
        return Math.max(-max, Math.min(max, v));
    }

    private static float dot(float[] a, float[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static float[] sub(float[] a, float[] b) {
        return new float[]{ a[0] - b[0], a[1] - b[1], a[2] - b[2] };
    }

    private static float len(float[] a) {
        return (float) Math.sqrt(dot(a, a));
    }

    private static float[] norm(float[] a) {
        float l = len(a);
        return l < 1e-9f ? a : new float[]{ a[0] / l, a[1] / l, a[2] / l };
    }

    private static float[] cross(float[] a, float[] b) {
        return new float[]{ a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0] };
    }

    /** v made square to the unit vectors u and w, unit, or null */
    private static float[] ortho(float[] v, float[] u, float[] w) {
        float[] r = v.clone();
        for (float[] x : new float[][]{ u, w }) {
            float d = dot(r, x);
            for (int i = 0; i < 3; i++) r[i] -= d * x[i];
        }
        return len(r) < 1e-6f ? null : norm(r);
    }
}
