package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A piece keeps its own room on Tomb's body (2026-12-04; Kiry: other mods' loose jackets look "horrendously inflated"
 * with the patch at high weight). A bone's map scales a point's whole distance from the bone, so a point already 3 cm
 * off the skin moved further than the skin under it: offline a bomber jacket got 3.0 cm more room than made at 130 kg, a
 * tee 1.1. The patch can only change each bone's map (the matrix palette), so per piece and bone a 4x4 P is worked out
 * once from the piece's own points: the least-squares map that moves them as if each took the bone's map at a point at
 * most G beyond the skin under it on its ray from the bone (the body's profile, from the Tomb add-on), and the map used
 * is I + (map - I) P. A bone whose points already sit well off the skin (its closest quarter) also follows the add-on's
 * plain rows (the skin as it grows) instead of the table's extra push. Offline (rough_tomb.py, scratchpad
 * rough1993/keep_bone2.py, 17 pieces): 130 kg, loose pieces +2.3 -> +0.6 cm over made, belly and waist +3.4 -> +0.4,
 * their skin out halved; tight pieces as before.
 * The game keeps no copy of a model's points once they are on the graphics card, so they are read as a model loads
 * (ModelMesh.onLoadedX: the processed scene's vertex array) - other mods' skinned models only, at most MAX_POINTS each.
 */
final class KeepRoom {
    /** points kept per model (a 20 000-point shirt: every 14th) */
    static final int MAX_POINTS = 1500;
    /** a bone's points closer than this to the bone (model units) say nothing about room: left as they are */
    private static final float MIN_R = 1e-4f;
    private static volatile boolean failed, ready;
    private static Field fSkinned, fVertices, fSkeleton, fSkelIndices, fNum, fFullPath;
    private static Method mElement;
    /** ModelMesh -> its points (other mods' skinned models) */
    private static final Map<Object, Cloud> clouds = Collections.synchronizedMap(new WeakHashMap<>());
    private static int captured, errors;

    private KeepRoom() {}

    /** a model's points in its own space: xyz, and per point four (body bone of FitTable.BONES or -1, weight) */
    static final class Cloud {
        final int n;
        final float[] xyz, w;
        final byte[] bone;

        Cloud(int n, float[] xyz, byte[] bone, float[] w) {
            this.n = n;
            this.xyz = xyz;
            this.bone = bone;
            this.w = w;
        }
    }

    /** the body's outermost skin round one bone: u = F (x - p); bins along u0 (step from s0) and round (u1, u2) */
    static final class Profile {
        final float[] p, f, r;
        final float s0, step;
        final int along, around;

        Profile(float[] p, float[] f, float s0, float step, int along, int around, float[] r) {
            this.p = p;
            this.f = f;
            this.s0 = s0;
            this.step = step;
            this.along = along;
            this.around = around;
            this.r = r;
        }

        /** the skin's radius round the bone in the direction of u (bone frame) */
        float radius(double u0, double u1, double u2) {
            int si = (int) Math.floor((u0 - s0) / step);
            si = Math.max(0, Math.min(along - 1, si));
            int ai = (int) Math.floor((Math.atan2(u2, u1) + Math.PI) / (2 * Math.PI) * around);
            ai = ((ai % around) + around) % around;
            return r[si * around + ai];
        }
    }

    /** per body bone: P (row-major 4x4) or null, and how far the piece's closest quarter sits off the skin (cm, NaN: unknown) */
    static final class Keep {
        final float[][] p;
        final float[] loose;
        final int points;

        Keep(float[][] p, float[] loose, int points) {
            this.p = p;
            this.loose = loose;
            this.points = points;
        }
    }

    // ---------------- reading the points as a model loads ----------------

    /** ModelMesh.onLoadedX(scene), before the game's own load: another mod's skinned model keeps (some of) its points */
    @SuppressWarnings("unchecked")
    static void capture(Object mesh, Object scene) {
        if (failed || mesh == null || scene == null) return;
        try {
            if (!ready) init(mesh, scene);
            if (failed) return;
            // (2026-12-06) the game sets fullPath only after onLoadedX (FileSystemImpl: handleResult -> this, then
            // FileTask_LoadMesh.done sets it), so on a first load it is still null here: kept for now, sorted out by
            // prune() / cloud() once the path is known. Checking it here (6.14) skipped every piece: none kept its room.
            String fp = (String) fFullPath.get(mesh);
            if (fp != null && !wanted(fp)) return;
            Object sm = fSkinned.get(scene);
            if (sm == null) return;                              // a static model
            if (fVertices == null) initSkinned(sm);
            if (failed) return;
            Object va = fVertices.get(sm), sk = fSkeleton.get(sm);
            if (va == null || sk == null) return;
            if (fNum == null) initArray(va);
            if (failed) return;
            Map<String, Integer> names = (Map<String, Integer>) fSkelIndices.get(sk);
            int nv = fNum.getInt(va);
            if (nv <= 0 || names == null || names.isEmpty()) return;
            int max = 0;
            for (Integer v : names.values()) if (v != null) max = Math.max(max, v);
            byte[] toBody = new byte[max + 1];
            Arrays.fill(toBody, (byte) -1);
            for (Map.Entry<String, Integer> e : names.entrySet()) {
                Integer i = e.getValue();
                int b = bodyBone(e.getKey());
                if (i != null && i >= 0 && i <= max && b >= 0) toBody[i] = (byte) b;
            }
            int step = Math.max(1, (nv + MAX_POINTS - 1) / MAX_POINTS);
            int n = (nv + step - 1) / step;
            float[] xyz = new float[n * 3], w = new float[n * 4];
            byte[] bone = new byte[n * 4];
            int k = 0;
            for (int i = 0; i < nv && k < n; i += step, k++) {
                for (int c = 0; c < 3; c++) xyz[k * 3 + c] = (Float) mElement.invoke(va, i, 0, c);
                for (int c = 0; c < 4; c++) {
                    float wt = (Float) mElement.invoke(va, i, 2, c);
                    int bi = Math.round((Float) mElement.invoke(va, i, 3, c));
                    bone[k * 4 + c] = bi >= 0 && bi < toBody.length ? toBody[bi] : -1;
                    w[k * 4 + c] = Float.isFinite(wt) ? wt : 0f;
                }
            }
            prune();
            clouds.put(mesh, new Cloud(k, xyz, bone, w));
            if (captured++ == 0) RBSHook.log("keep room: other mods' clothes keep a copy of some of their points as they load (at most " + MAX_POINTS + " each)");
        } catch (Throwable t) {
            if (errors++ < 3) RBSHook.warn("keep room: could not read a model's points (it grows as before): " + t);
        }
    }

    /** another mod's model (a mod's or the Workshop's folder), not one of ours */
    static boolean wanted(String path) {
        if (path == null) return false;
        String p = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        if (p.contains("realbodyshape") || p.contains("rbs_built")) return false;
        return p.contains("/mods/") || p.contains("/workshop/");
    }

    /** a bone name -> FitTable.BONES index (the skirt / backpack bones by FitTable.ALIAS), or -1 */
    static int bodyBone(String name) {
        if (name == null) return -1;
        for (int i = 0; i < FitTable.BONES.length; i++) if (FitTable.BONES[i].equals(name)) return i;
        for (int i = 0; i + 1 < FitTable.ALIAS.length; i += 2) {
            if (FitTable.ALIAS[i].equals(name)) {
                for (int j = 0; j < FitTable.BONES.length; j++) if (FitTable.BONES[j].equals(FitTable.ALIAS[i + 1])) return j;
            }
        }
        return -1;
    }

    /** the points kept for a model - only another mod's (its path known by now) */
    static Cloud cloud(Object mesh) {
        if (mesh == null) return null;
        Cloud c = clouds.get(mesh);
        if (c != null && !keep(mesh)) {
            clouds.remove(mesh);
            return null;
        }
        return c;
    }

    /** false once the model's path is known and it is the game's or ours (true while it is still unknown) */
    private static boolean keep(Object mesh) {
        try {
            String fp = fFullPath == null ? null : (String) fFullPath.get(mesh);
            return fp == null || wanted(fp);
        } catch (Throwable t) {
            return false;
        }
    }

    /** the models kept while their path was unknown that turned out to be the game's or ours: dropped */
    private static void prune() {
        synchronized (clouds) {
            clouds.keySet().removeIf(m -> m != null && !keep(m));
        }
    }

    // ---------------- per piece and bone ----------------

    /**
     * P and looseness per body bone for these points. c: the mesh's space -> the body's (12 floats, MeshSpace), or null
     * for the body's own; prof: by FitTable.BONES (null where none); g: how far beyond the skin the bone's map still
     * grows a point (model units)
     */
    static Keep analyse(Cloud cl, float[] c, Profile[] prof, float g) {
        int nb = FitTable.BONES.length;
        double[][] S = new double[nb][], H = new double[nb][];
        double[] W = new double[nb];
        float[][] gaps = new float[nb][];
        int[] ng = new int[nb];
        double[] x = new double[3], u = new double[3], xs = new double[3];
        for (int k = 0; k < cl.n; k++) {
            double px = cl.xyz[k * 3], py = cl.xyz[k * 3 + 1], pz = cl.xyz[k * 3 + 2];
            if (c != null) {
                x[0] = c[0] * px + c[1] * py + c[2] * pz + c[3];
                x[1] = c[4] * px + c[5] * py + c[6] * pz + c[7];
                x[2] = c[8] * px + c[9] * py + c[10] * pz + c[11];
            } else {
                x[0] = px;
                x[1] = py;
                x[2] = pz;
            }
            for (int j = 0; j < 4; j++) {
                int b = cl.bone[k * 4 + j];
                float w = cl.w[k * 4 + j];
                if (b < 0 || b >= nb || w <= 0f || prof[b] == null) continue;
                Profile pr = prof[b];
                for (int r = 0; r < 3; r++) {
                    u[r] = pr.f[r * 3] * (x[0] - pr.p[0]) + pr.f[r * 3 + 1] * (x[1] - pr.p[1]) + pr.f[r * 3 + 2] * (x[2] - pr.p[2]);
                }
                double rad = Math.hypot(u[1], u[2]);
                double skin = pr.radius(u[0], u[1], u[2]);
                double kk = rad < MIN_R ? 1.0 : Math.min(1.0, (skin + g) / rad);
                // the point pulled in to at most g beyond the skin: p + F^T (u0, k u1, k u2)
                for (int r = 0; r < 3; r++) {
                    xs[r] = pr.p[r] + pr.f[r] * u[0] + pr.f[3 + r] * kk * u[1] + pr.f[6 + r] * kk * u[2];
                }
                if (S[b] == null) {
                    S[b] = new double[16];
                    H[b] = new double[16];
                }
                for (int r = 0; r < 4; r++) {
                    double sr = r < 3 ? xs[r] : 1.0, hr = r < 3 ? x[r] : 1.0;
                    for (int q = 0; q < 4; q++) {
                        double hq = q < 3 ? x[q] : 1.0;
                        S[b][r * 4 + q] += w * sr * hq;
                        H[b][r * 4 + q] += w * hr * hq;
                    }
                }
                W[b] += w;
                if (w > 0.3f) {
                    if (gaps[b] == null) gaps[b] = new float[64];
                    if (ng[b] == gaps[b].length) gaps[b] = Arrays.copyOf(gaps[b], ng[b] * 2);
                    gaps[b][ng[b]++] = (float) ((rad - skin) * 100.0);
                }
            }
        }
        float[][] P = new float[nb][];
        float[] loose = new float[nb];
        for (int b = 0; b < nb; b++) {
            loose[b] = Float.NaN;
            if (S[b] == null || W[b] < 1e-3) continue;
            double lam = 1e-4 * W[b];
            double[] s = S[b].clone(), h = H[b].clone();
            for (int i = 0; i < 4; i++) {
                s[i * 4 + i] += lam;
                h[i * 4 + i] += lam;
            }
            double[] hi = inverse4(h);
            if (hi == null) continue;
            float[] p = new float[16];
            boolean ok = true;
            for (int r = 0; r < 4; r++) {
                for (int q = 0; q < 4; q++) {
                    double v = 0;
                    for (int m = 0; m < 4; m++) v += s[r * 4 + m] * hi[m * 4 + q];
                    p[r * 4 + q] = (float) v;
                    if (!Double.isFinite(v) || Math.abs(v) > 100) ok = false;
                }
            }
            if (ok) P[b] = p;
            if (ng[b] >= 8) {
                float[] gs = Arrays.copyOf(gaps[b], ng[b]);
                Arrays.sort(gs);
                loose[b] = gs[(int) Math.floor(0.25 * (gs.length - 1))];
            }
        }
        return new Keep(P, loose, cl.n);
    }

    /** how much of a bone goes over to the plain rows: 0 at lo cm off the skin (or unknown), 1 from hi (kp = g, lo, hi) */
    static float plainShare(float loose, float[] kp) {
        return Float.isNaN(loose) ? 0f : Math.max(0f, Math.min(1f, (loose - kp[1]) / Math.max(1e-3f, kp[2] - kp[1])));
    }

    /** the bone's map that keeps the piece's room: table map a and plain map a2 (null: not needed) mixed, then P */
    static float[] mix(float[] a, float[] a2, float share, float[] p) {
        float[] m = a;
        if (a2 != null && share > 0f) {
            m = new float[12];
            for (int j = 0; j < 12; j++) m[j] = (1f - share) * a[j] + share * a2[j];
        }
        return apply(m, p);
    }

    /** a 12-float map a (y = A x + t) -> I + (a - I) P */
    static float[] apply(float[] a, float[] p) {
        float[] n = new float[12];
        for (int r = 0; r < 3; r++) {
            for (int q = 0; q < 4; q++) n[r * 4 + q] = a[r * 4 + q] - (q == r ? 1f : 0f);
        }
        float[] o = new float[12];
        for (int r = 0; r < 3; r++) {
            for (int q = 0; q < 4; q++) {
                float v = 0f;
                for (int m = 0; m < 4; m++) v += n[r * 4 + m] * p[m * 4 + q];
                o[r * 4 + q] = v + (q == r ? 1f : 0f);
            }
        }
        return o;
    }

    // ---------------- how far a piece sits off the skin (2026-12-06) ----------------

    /** cm off the skin of the point x (body bind space) round this bone's profile: its distance from the bone less the skin's */
    static float gapAt(Profile pr, float[] x) {
        if (pr == null || x == null) return Float.NaN;
        double u0 = 0, u1 = 0, u2 = 0;
        for (int q = 0; q < 3; q++) {
            double d = x[q] - pr.p[q];
            u0 += pr.f[q] * d;
            u1 += pr.f[3 + q] * d;
            u2 += pr.f[6 + q] * d;
        }
        return (float) ((Math.hypot(u1, u2) - pr.radius(u0, u1, u2)) * 100.0);
    }

    /**
     * Per body bone, how far the piece's points sit off the skin with the maps used now (cm, the q quantile of the
     * points on that bone; NaN: too few): each point moved by its bone's map (maps[b], 12 floats, null: as it is), the
     * skin under it (the profile's point on the same ray) by the skin's own growth (skin[b], null: as it is), both
     * measured round the bone in its rest frame. The gear over the piece must clear it (user, 2026-12-06: the hanging
     * gear sank into another mod's open flannel). c: the mesh's space -> the body's (MeshSpace), null for the body's own.
     */
    static float[] reach(Cloud cl, float[] c, Profile[] prof, float[][] maps, float[][] skin, double q) {
        int nb = FitTable.BONES.length;
        float[][] gaps = new float[nb][];
        int[] ng = new int[nb];
        float[] x = new float[3], xs = new float[3];
        for (int k = 0; k < cl.n; k++) {
            float px = cl.xyz[k * 3], py = cl.xyz[k * 3 + 1], pz = cl.xyz[k * 3 + 2];
            if (c != null) {
                x[0] = c[0] * px + c[1] * py + c[2] * pz + c[3];
                x[1] = c[4] * px + c[5] * py + c[6] * pz + c[7];
                x[2] = c[8] * px + c[9] * py + c[10] * pz + c[11];
            } else {
                x[0] = px;
                x[1] = py;
                x[2] = pz;
            }
            for (int j = 0; j < 4; j++) {
                int b = cl.bone[k * 4 + j];
                if (b < 0 || b >= nb || cl.w[k * 4 + j] <= 0.3f || prof[b] == null) continue;
                Profile pr = prof[b];
                double u0 = 0, u1 = 0, u2 = 0;
                for (int r = 0; r < 3; r++) {
                    double d = x[r] - pr.p[r];
                    u0 += pr.f[r] * d;
                    u1 += pr.f[3 + r] * d;
                    u2 += pr.f[6 + r] * d;
                }
                double rad = Math.hypot(u1, u2);
                if (rad < MIN_R) continue;
                double kk = pr.radius(u0, u1, u2) / rad;
                for (int r = 0; r < 3; r++) xs[r] = (float) (pr.p[r] + pr.f[r] * u0 + pr.f[3 + r] * kk * u1 + pr.f[6 + r] * kk * u2);
                float g = (float) ((radial(pr, maps == null ? null : maps[b], x) - radial(pr, skin == null ? null : skin[b], xs)) * 100.0);
                if (!Float.isFinite(g)) continue;
                if (gaps[b] == null) gaps[b] = new float[64];
                if (ng[b] == gaps[b].length) gaps[b] = Arrays.copyOf(gaps[b], ng[b] * 2);
                gaps[b][ng[b]++] = g;
            }
        }
        float[] out = new float[nb];
        for (int b = 0; b < nb; b++) {
            out[b] = Float.NaN;
            if (ng[b] < 8) continue;
            float[] gs = Arrays.copyOf(gaps[b], ng[b]);
            Arrays.sort(gs);
            out[b] = gs[(int) Math.floor(q * (gs.length - 1))];
        }
        return out;
    }

    /** the distance from the bone (its rest frame) of the point x after the map m (12 floats, null: none) */
    private static double radial(Profile pr, float[] m, float[] x) {
        double y0 = x[0], y1 = x[1], y2 = x[2];
        if (m != null) {
            y0 = m[0] * x[0] + m[1] * x[1] + m[2] * x[2] + m[3];
            y1 = m[4] * x[0] + m[5] * x[1] + m[6] * x[2] + m[7];
            y2 = m[8] * x[0] + m[9] * x[1] + m[10] * x[2] + m[11];
        }
        y0 -= pr.p[0];
        y1 -= pr.p[1];
        y2 -= pr.p[2];
        double u1 = pr.f[3] * y0 + pr.f[4] * y1 + pr.f[5] * y2, u2 = pr.f[6] * y0 + pr.f[7] * y1 + pr.f[8] * y2;
        return Math.hypot(u1, u2);
    }

    /** 4x4 inverse (row-major, Gauss-Jordan with pivoting), null when singular */
    static double[] inverse4(double[] m) {
        double[] a = m.clone(), inv = new double[16];
        for (int i = 0; i < 4; i++) inv[i * 4 + i] = 1;
        for (int col = 0; col < 4; col++) {
            int piv = col;
            for (int r = col + 1; r < 4; r++) if (Math.abs(a[r * 4 + col]) > Math.abs(a[piv * 4 + col])) piv = r;
            if (Math.abs(a[piv * 4 + col]) < 1e-15) return null;
            if (piv != col) {
                for (int q = 0; q < 4; q++) {
                    double t = a[col * 4 + q]; a[col * 4 + q] = a[piv * 4 + q]; a[piv * 4 + q] = t;
                    t = inv[col * 4 + q]; inv[col * 4 + q] = inv[piv * 4 + q]; inv[piv * 4 + q] = t;
                }
            }
            double d = a[col * 4 + col];
            for (int q = 0; q < 4; q++) {
                a[col * 4 + q] /= d;
                inv[col * 4 + q] /= d;
            }
            for (int r = 0; r < 4; r++) {
                if (r == col) continue;
                double f = a[r * 4 + col];
                if (f == 0) continue;
                for (int q = 0; q < 4; q++) {
                    a[r * 4 + q] -= f * a[col * 4 + q];
                    inv[r * 4 + q] -= f * inv[col * 4 + q];
                }
            }
        }
        return inv;
    }

    /**
     * one tombprof= row (sex bone p(3) F(9) s0 step along around radii...) into t[sex][bone]; false when it does not
     * read (then that bone keeps the table's fit)
     */
    static boolean profRow(String v, Profile[][] t) {
        String[] f = v.trim().split("\\s+");
        if (f.length < 18) return false;
        int sex = f[0].equals("Female") ? 0 : f[0].equals("Male") ? 1 : -1;
        int bone = -1;
        for (int i = 0; i < FitTable.BONES.length; i++) if (FitTable.BONES[i].equals(f[1])) bone = i;
        if (sex < 0 || bone < 0) return false;
        try {
            float[] p = new float[3], fr = new float[9];
            for (int i = 0; i < 3; i++) p[i] = Float.parseFloat(f[2 + i]);
            for (int i = 0; i < 9; i++) fr[i] = Float.parseFloat(f[5 + i]);
            float s0 = Float.parseFloat(f[14]), step = Float.parseFloat(f[15]);
            int along = Integer.parseInt(f[16]), around = Integer.parseInt(f[17]);
            if (along < 1 || around < 4 || along * around > 4000 || f.length != 18 + along * around || !(step > 0f)) return false;
            float[] r = new float[along * around];
            for (int i = 0; i < r.length; i++) {
                r[i] = Float.parseFloat(f[18 + i]);
                if (!Float.isFinite(r[i]) || r[i] < 0f || r[i] > 2f) return false;
            }
            for (float x : p) if (!Float.isFinite(x) || Math.abs(x) > 10f) return false;
            for (float x : fr) if (!Float.isFinite(x) || Math.abs(x) > 1.01f) return false;
            if (!Float.isFinite(s0)) return false;
            if (t[sex] == null) t[sex] = new Profile[FitTable.BONES.length];
            t[sex][bone] = new Profile(p, fr, s0, step, along, around, r);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---------------- reflection ----------------

    private static synchronized void init(Object mesh, Object scene) {
        if (ready || failed) return;
        try {
            fFullPath = field(mesh.getClass(), "fullPath");
            fSkinned = field(scene.getClass(), "skinnedMesh");
            ready = true;
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("keep room: cannot read models as they load, loose clothes grow as before: " + e);
        }
    }

    private static synchronized void initSkinned(Object sm) {
        if (fVertices != null || failed) return;
        try {
            fSkeleton = field(sm.getClass(), "skeleton");
            fVertices = field(sm.getClass(), "vertices");
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("keep room: cannot read a model's points, loose clothes grow as before: " + e);
        }
    }

    private static synchronized void initArray(Object va) {
        if (fNum != null || failed) return;
        try {
            Class<?> skel = Class.forName("zombie.core.skinnedmodel.model.jassimp.ImportedSkeleton", false, va.getClass().getClassLoader());
            fSkelIndices = field(skel, "boneIndices");
            mElement = va.getClass().getMethod("getElementFloat", int.class, int.class, int.class);
            fNum = field(va.getClass(), "numVertices");
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("keep room: cannot read a model's points, loose clothes grow as before: " + e);
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // up to the superclass
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }
}
