package rbs;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.zip.GZIPInputStream;

/**
 * Clothes made for the game's body on the body another mod gives everyone (Showcase, VSGirlBody; user, 2026-12-20: a
 * shirt and a skirt of a clothing mod with the body coming through). That body is not ours and neither are its clothes:
 * only the pieces nobody refitted to it are moved, once, as their model loads - every point by how much further out (or
 * in) the other body's skin is than the game's there, then pushed out where it would still lie under that skin. Nothing
 * is done per frame, and the player, zombies, corpses and other players all draw the same moved model; Fit's thin and fat
 * zombies come on top, as for the clothes the body's own mod refitted.
 *
 * The bodies' outlines are tables in Real Body Shape's media/rbsfit/ (carry/make_tables.py), one per body mod and sex: the
 * trunk and each limb, how far the skin is from the middle by height and direction. No table for the body the game
 * loads: nothing here runs. Left as they are: the body mod's own pieces, pieces of mods that ask for that mod
 * (mod.info require=), pieces women and men share (one model, two bodies), and what hangs on the head, hands and feet.
 */
final class Carry {
    /** cloth stays this far off the other body's skin, plus ROOM of the room the piece has on the game's body (model units) */
    private static final float OFF = 0.35f / 183f, ROOM = 0.5f, ROOM_MAX = 0.008f;
    /** where the other body is slimmer the cloth goes in by this much of it, at most IN_MAX */
    private static final float IN = 0.3f, IN_MAX = 0.0055f;
    /** points this deep under / far over the game's skin are not pushed (a lining, a cape) */
    private static final float DEEP = -0.012f, FAR = 0.06f;
    /** pushes out: at most so many, so far each, so far in all */
    private static final int PASSES = 4, PASSES_BIG = 2, BIG = 12000;
    private static final float PUSH = 0.015f, PUSH_ALL = 0.025f;
    private static final int MAGIC = 0x52424631;

    private static volatile boolean failed, ready;
    private static Method getPath, pathGetPath, mStore, mGetElement, mNumElements;
    private static Field fSkinned, fVertices, fElements, fSkeleton, fIndices, fOffsets, fNum, fBuffer, fFormat, fStride, fOffset, fType;
    private static int errors, logs, moved, shared;

    private Carry() {}

    // ---------------- the body the game loads now, and its table ----------------

    /** one outline: distances from an axis, rows along it and directions round it */
    static final class Frame {
        final String name;
        final double[] o, ax, e1, e2;
        final double n0, step;
        final int rows, around;
        /** the game's body smoothed along the axis, the other body smoothed and as it is */
        final float[] game, other, skin;

        Frame(String name, double[] v, int rows, int around, float[] game, float[] other) {
            this.name = name;
            this.o = Arrays.copyOfRange(v, 0, 3);
            this.ax = Arrays.copyOfRange(v, 3, 6);
            this.e1 = Arrays.copyOfRange(v, 6, 9);
            this.e2 = new double[]{ ax[1] * e1[2] - ax[2] * e1[1], ax[2] * e1[0] - ax[0] * e1[2], ax[0] * e1[1] - ax[1] * e1[0] };
            this.n0 = v[9];
            this.step = v[10];
            this.rows = rows;
            this.around = around;
            this.skin = other;
            this.game = smooth(game, rows, around);
            this.other = smooth(other, rows, around);
        }

        private static float[] smooth(float[] r, int rows, int around) {
            float[] s = new float[r.length];
            int[] w = { 1, 2, 3, 2, 1 };
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < around; j++) {
                    float t = 0f;
                    for (int k = -2; k <= 2; k++) t += w[k + 2] * r[Math.max(0, Math.min(rows - 1, i + k)) * around + j];
                    s[i * around + j] = t / 9f;
                }
            }
            return s;
        }

        /** p: {height, distance from the axis, direction (radians), outward x, y, z} of the point */
        void polar(double x, double y, double z, double[] p) {
            x -= o[0];
            y -= o[1];
            z -= o[2];
            double h = x * ax[0] + y * ax[1] + z * ax[2];
            double u = x * e1[0] + y * e1[1] + z * e1[2], v = x * e2[0] + y * e2[1] + z * e2[2];
            double r = Math.sqrt(u * u + v * v), k = 1 / Math.max(r, 1e-6);
            p[0] = h;
            p[1] = r;
            p[2] = Math.atan2(v, u);
            p[3] = (x - h * ax[0]) * k;
            p[4] = (y - h * ax[1]) * k;
            p[5] = (z - h * ax[2]) * k;
        }

        /** the table's distance at the polar place p */
        double at(float[] t, double[] p) {
            double f = Math.max(0, Math.min(rows - 1.001, (p[0] - n0) / step)), g = (p[2] + Math.PI) / (2 * Math.PI) * around - 0.5;
            int i = (int) f, j = (int) Math.floor(g);
            double u = f - i, w = g - j;
            int a = Math.floorMod(j, around), b = (a + 1) % around, r = i * around, q = r + around;
            return (1 - u) * ((1 - w) * t[r + a] + w * t[r + b]) + u * ((1 - w) * t[q + a] + w * t[q + b]);
        }
    }

    static final class Table {
        final String name;
        /** bone -> the inverse of the game's own offset (12 floats, y = A x + t) */
        final Map<String, float[]> game;
        final Frame[] frames;

        Table(String name, Map<String, float[]> game, Frame[] frames) {
            this.name = name;
            this.game = game;
            this.frames = frames;
        }
    }

    static Table read(File f) throws IOException {
        byte[] all;
        try (GZIPInputStream in = new GZIPInputStream(new FileInputStream(f))) {
            all = in.readAllBytes();
        }
        ByteBuffer b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt() != MAGIC) throw new IOException("not a table of this version");
        Map<String, float[]> game = new HashMap<>();
        for (int n = b.getInt(); n > 0; n--) {
            String s = name(b);
            float[] m = new float[12];
            for (int i = 0; i < 12; i++) m[i] = b.getFloat();
            game.put(s, m);
        }
        int around = b.getInt();
        Frame[] fr = new Frame[b.getInt()];
        for (int k = 0; k < fr.length; k++) {
            String s = name(b);
            double[] v = new double[11];
            for (int i = 0; i < 11; i++) v[i] = b.getFloat();
            int rows = b.getInt();
            if (rows < 2 || around < 4 || (long) rows * around > b.remaining()) throw new IOException("damaged table");
            float[][] r = new float[2][rows * around];
            for (float[] q : r) for (int i = 0; i < q.length; i++) q[i] = (b.getShort() & 0xffff) * 1e-5f;
            fr[k] = new Frame(s, v, rows, around, r[0], r[1]);
        }
        return new Table(f.getName(), game, fr);
    }

    private static String name(ByteBuffer b) {
        byte[] s = new byte[b.get() & 0xff];
        b.get(s);
        return new String(s, StandardCharsets.US_ASCII);
    }

    private static final String[] BODY = { "media/models_X/Skinned/FemaleBody", "media/models_X/Skinned/MaleBody" };
    /** by sex: the body's file the table below is for */
    private static final String[] bodyFile = new String[2];
    private static final Table[] tables = new Table[2];
    private static final Mod[] bodyMod = new Mod[2];

    private static Table table(int sex) {
        String f = where(BODY[sex]);
        if (f == null) return null;
        if (f.equals(bodyFile[sex])) return tables[sex];
        bodyFile[sex] = f;
        tables[sex] = null;
        Mod m = bodyMod[sex] = modOf(f);
        if (m == null) return null;
        for (String id : m.ids) {
            String p = Clean.fileOf("media/rbsfit/" + id + (sex == 0 ? "_f.bin" : "_m.bin"));
            if (p == null) continue;
            try {
                tables[sex] = read(new File(p));
                RBSHook.log("clothes: " + (sex == 0 ? "women" : "men") + " have the body of another mod (" + id
                        + ") - clothes made for the game's body are fitted to it as they load");
            } catch (Throwable t) {
                RBSHook.warn("clothes: the table for " + id + " could not be read, clothes made for the game's body stay as they are on it: " + t);
            }
            break;
        }
        return tables[sex];
    }

    /** the file the game loads for a model without its extension, or null (a name can end in "|" and one mesh of it) */
    private static String where(String model) {
        int bar = model.indexOf('|');
        if (bar >= 0) model = model.substring(0, bar);
        for (String e : new String[]{ ".fbx", ".glb", ".x" }) {
            String f = Clean.fileOf(model + e);
            if (f != null) return f;
        }
        return null;
    }

    // ---------------- whose file ----------------

    /** the mod a file is in: its folder, its ids, what it asks for, and its Workshop item ("" when not from there) */
    private static final class Mod {
        String dir, item = "";
        final Set<String> ids = new HashSet<>(), requires = new HashSet<>();
        /** ids of every mod in the same Workshop item (a body mod comes in several sizes) */
        final Set<String> family = new HashSet<>();
    }

    private static final Map<String, Mod> mods = new HashMap<>();

    private static Mod modOf(String file) {
        String p = file.replace('\\', '/');
        int m = p.toLowerCase(Locale.ROOT).lastIndexOf("/media/");
        if (m <= 0) return null;
        File ver = new File(p.substring(0, m)), dir = ver;
        if (version(ver) && ver.getParentFile() != null) dir = ver.getParentFile();
        String key = dir.getPath().replace('\\', '/').toLowerCase(Locale.ROOT);
        Mod r = mods.get(key);
        if (r != null) return r;
        r = new Mod();
        r.dir = key;
        info(dir, r.ids, r.requires);
        int w = key.lastIndexOf("/108600/");
        if (w >= 0) {
            int e = key.indexOf('/', w + 8);
            if (e > 0) r.item = key.substring(w + 8, e);
        }
        if (!r.item.isEmpty() && dir.getParentFile() != null) {
            File[] l = dir.getParentFile().listFiles(File::isDirectory);
            if (l != null) for (File f : l) info(f, r.family, null);
        }
        r.family.addAll(r.ids);
        mods.put(key, r);
        return r;
    }

    /** a mod's "common" or game version folder (42, 42.13...) */
    private static boolean version(File d) {
        return d.getName().matches("(?i)common|\\d[\\d.]*") && !new File(d, "42").isDirectory();
    }

    /** id= and require= of the mod.info files in a mod's folder and its version folders */
    private static void info(File dir, Set<String> ids, Set<String> requires) {
        List<File> at = new ArrayList<>(List.of(dir));
        File[] l = dir.listFiles(f -> f.isDirectory() && version(f));
        if (l != null) at.addAll(Arrays.asList(l));
        for (File d : at) {
            File f = new File(d, "mod.info");
            if (!f.isFile() || f.length() > 200_000) continue;
            try {
                for (String s : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("[\\r\\n]+")) {
                    int e = s.indexOf('=');
                    if (e < 0) continue;
                    String k = s.substring(0, e).replace("\ufeff", "").trim().toLowerCase(Locale.ROOT);
                    Set<String> to = k.equals("id") ? ids : k.equals("require") ? requires : null;
                    if (to == null) continue;
                    for (String v : s.substring(e + 1).split("[,;]")) {
                        v = v.replace("\\", "").trim().toLowerCase(Locale.ROOT);
                        if (!v.isEmpty()) to.add(v);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // no id to go by: a mod without a table
            }
        }
    }

    /** a piece its author made for this body: the body mod's own, or of a mod that asks for it */
    private static boolean madeFor(String file, Mod body) {
        if (file == null || body == null) return false;
        Mod m = modOf(file);
        if (m == null) return false;
        if (m.dir.equals(body.dir) || (!m.item.isEmpty() && m.item.equals(body.item))) return true;
        for (String r : m.requires) if (body.family.contains(r)) return true;
        return false;
    }

    // ---------------- who wears a model ----------------

    private static Method smAllItems, itemName, itemAsset, ciModel, ciAlt, assetReady;
    private static Object scripts;
    private static boolean itemsFailed;
    private static int itemErrors, itemCount = -1;
    /** model (as MeshInfo.norm) -> 1 women, 2 men, 3 both */
    private static final Map<String, Integer> wornBy = new HashMap<>();
    /** clothing items whose files are not read yet */
    private static List<Object> waiting = new ArrayList<>();

    private static long listedAt;

    /** 0: no clothing item has this model */
    private static int wearers(String path) {
        // the game makes its whole item list anew when asked: every 2 s, sooner for a model not seen yet
        long now = System.nanoTime();
        items(itemCount < 0 || now - listedAt > (wornBy.containsKey(path) ? 2_000_000_000L : 200_000_000L));
        Integer s = wornBy.get(path);
        return s == null ? 0 : s;
    }

    private static void items(boolean list) {
        if (itemsFailed) return;
        try {
            if (smAllItems == null) {
                ClassLoader cl = Carry.class.getClassLoader();
                Class<?> sm = Class.forName("zombie.scripting.ScriptManager", false, cl);
                Class<?> item = Class.forName("zombie.scripting.objects.Item", false, cl);
                Class<?> ci = Class.forName("zombie.core.skinnedmodel.population.ClothingItem", false, cl);
                itemName = item.getMethod("getClothingItem");
                itemAsset = item.getMethod("getClothingItemAsset");
                ciModel = ci.getMethod("getModel", boolean.class);
                ciAlt = ci.getMethod("getAltModel", boolean.class);
                assetReady = ci.getMethod("isReady");
                scripts = sm.getField("instance").get(null);
                smAllItems = sm.getMethod("getAllItems");
            }
        } catch (Throwable e) {
            itemsFailed = true;
            RBSHook.warn("clothes: cannot read the clothing items, clothes made for the game's body stay as they are on another mod's: " + e);
            return;
        }
        try {
            if (list) {
                Object all = smAllItems.invoke(scripts);
                if (!(all instanceof Collection)) return;
                listedAt = System.nanoTime();
                int n = ((Collection<?>) all).size();
                if (n != itemCount) {
                    itemCount = n;
                    wornBy.clear();
                    waiting = new ArrayList<>((Collection<?>) all);
                }
            }
            if (waiting.isEmpty()) return;
            List<Object> still = new ArrayList<>();
            for (Object it : waiting) {
                if (it == null) continue;
                Object c = itemAsset.invoke(it);
                if (c == null) {
                    Object s = itemName.invoke(it);
                    if (s instanceof String && !((String) s).isEmpty()) still.add(it);
                    continue;
                }
                if (!(Boolean) assetReady.invoke(c)) {
                    still.add(it);
                    continue;
                }
                for (Method g : new Method[]{ ciModel, ciAlt }) {
                    for (int sex = 1; sex <= 2; sex++) {
                        Object s = g.invoke(c, sex == 1);
                        if (s instanceof String && !((String) s).isEmpty()) wornBy.merge(MeshInfo.norm((String) s), sex, (a, b) -> a | b);
                    }
                }
            }
            waiting = still;
        } catch (Throwable e) {
            if (itemErrors++ < 3) RBSHook.warn("clothes: reading the clothing items: " + e + " - tried again with the next model");
        }
    }

    // ---------------- a model loads ----------------

    /** vertex arrays moved already (a scene handed in twice must not be moved twice) */
    private static final Map<Object, Boolean> done = Collections.synchronizedMap(new WeakHashMap<>());

    /** ModelMesh.onLoadedX(scene), before the game's own load puts the points on the graphics card. Never throws. */
    static void load(Object mesh, Object scene) {
        if (failed || mesh == null || scene == null) return;
        try {
            one(mesh, scene);
        } catch (Throwable t) {
            if (++errors >= 10) {
                failed = true;
                RBSHook.warn("clothes: fitting to another mod's body switched off after repeated errors: " + t);
            } else if (errors <= 2) RBSHook.warn("clothes: a piece stays as it is on another mod's body: " + t);
        }
    }

    private static synchronized void one(Object mesh, Object scene) throws Exception {
        Table women = table(0), men = table(1);
        if (women == null && men == null) return;
        if (!ready) init(scene);
        Object sm = fSkinned.get(scene);
        if (sm == null) return;                                  // a static model (a hat, a thing in the hand)
        Object ap = getPath.invoke(mesh);
        Object name = ap == null ? null : pathGetPath.invoke(ap);
        if (!(name instanceof String)) return;
        String path = MeshInfo.norm((String) name), piece = path.startsWith(Clean.DIR) ? path.substring(Clean.DIR.length()) : path;
        if (piece.startsWith("skinned/rbsbody/")) return;        // a body of its own and its clothes
        int who = wearers(piece);
        if (who == 0) return;
        if (who == 3) {
            if (shared++ < 3) RBSHook.log("clothes: " + piece + " is one model for women and men - as it is on another mod's body");
            return;
        }
        Table t = who == 1 ? women : men;
        if (t == null || madeFor(where("media/models_X/" + path), bodyMod[who - 1])) return;
        Object va = fVertices.get(sm), sk = fSkeleton.get(sm);
        int[] faces = (int[]) fElements.get(sm);
        if (va == null || sk == null || faces == null || faces.length < 3 || done.put(va, Boolean.TRUE) != null) return;
        long t0 = System.nanoTime();
        float far = move(t, sk, va, faces);
        if (far <= 0f) return;
        moved++;
        if (logs < 6) {
            logs++;
            RBSHook.log(String.format(Locale.ROOT, "clothes: %s fitted to it (up to %.1f cm, %d ms)", piece, far * 183, (System.nanoTime() - t0) / 1_000_000));
        } else if (moved == 50 || moved == 200) RBSHook.log("clothes: " + moved + " models fitted to another mod's body so far");
    }

    /** the furthest a point went (model units), 0: nothing moved. Nothing is written before every number is good. */
    @SuppressWarnings("unchecked")
    private static float move(Table t, Object skeleton, Object va, int[] faces) throws Exception {
        int n = fNum.getInt(va);
        Object format = fFormat.get(va);
        ByteBuffer buf = (ByteBuffer) fBuffer.get(va);
        Map<String, Integer> names = (Map<String, Integer>) fIndices.get(skeleton);
        List<Object> offsets = (List<Object>) fOffsets.get(skeleton);
        if (n <= 0 || buf == null || names == null || offsets == null) return 0f;
        int stride = fStride.getInt(format);
        int pos = element(format, "VertexArray"), normal = element(format, "NormalArray");
        int weight = element(format, "BlendWeightArray"), index = element(format, "BlendIndexArray");
        if (stride <= 0 || pos < 0 || weight < 0 || index < 0) throw new IllegalStateException("unknown vertex layout");
        for (int f : faces) if (f < 0 || f >= n) throw new IllegalStateException("faces outside the points");

        // each bone: the mesh's space -> the game's (MeshSpace's C), and the outline it goes by
        int max = -1;
        for (Integer i : names.values()) if (i != null) max = Math.max(max, i);
        float[][] toGame = new float[max + 1][], m = new float[max + 1][];
        int[] frame = new int[max + 1];
        Arrays.fill(frame, -1);
        float col = 0, row = 0;
        for (int i = 0; i <= max && i < offsets.size(); i++) {
            if (offsets.get(i) == null) continue;
            m[i] = matrix(offsets.get(i));
            col += Math.abs(m[i][12]) + Math.abs(m[i][13]) + Math.abs(m[i][14]);
            row += Math.abs(m[i][3]) + Math.abs(m[i][7]) + Math.abs(m[i][11]);
        }
        boolean cols = col > row;                                // where these matrices keep their translation (as Fit.layout)
        float[] whole = null;
        int best = 99;
        for (Map.Entry<String, Integer> e : names.entrySet()) {
            Integer i = e.getValue();
            if (i == null || i < 0 || i > max) continue;
            frame[i] = frameOf(t, e.getKey());
            float[] h = t.game.get(e.getKey());
            if (h == null || m[i] == null || identity(m[i])) continue;
            toGame[i] = MeshSpace.mul(h, affine(m[i], cols));
            int k = Arrays.asList(WHOLE).indexOf(e.getKey());
            if (k >= 0 && k < best) {
                best = k;
                whole = toGame[i];
            }
        }
        for (int i = 0; i <= max && whole == null; i++) whole = toGame[i];      // a shoe: only calf and foot
        if (whole == null) return 0f;                            // not on the game's skeleton

        double[] x = new double[n * 3];
        float[][] back = new float[n][], share = new float[t.frames.length][];
        boolean any = false;
        for (int v = 0; v < n; v++) {
            int at = v * stride;
            float px = buf.getFloat(at + pos), py = buf.getFloat(at + pos + 4), pz = buf.getFloat(at + pos + 8);
            float[] c = new float[12];
            float total = 0f;
            for (int j = 0; j < 4; j++) {
                float w = buf.getFloat(at + weight + 4 * j);
                int b = Math.round(buf.getFloat(at + index + 4 * j));
                if (!(w > 0f) || b < 0 || b > max) continue;
                float[] g = toGame[b] != null ? toGame[b] : whole;
                for (int q = 0; q < 12; q++) c[q] += w * g[q];
                total += w;
            }
            if (total > 1e-6f) {
                for (int q = 0; q < 12; q++) c[q] /= total;
                for (int j = 0; j < 4; j++) {
                    float w = buf.getFloat(at + weight + 4 * j);
                    int b = Math.round(buf.getFloat(at + index + 4 * j));
                    if (!(w > 0f) || b < 0 || b > max || frame[b] < 0) continue;
                    if (share[frame[b]] == null) share[frame[b]] = new float[n];
                    share[frame[b]][v] += w / total;
                    any = true;
                }
            } else c = whole;
            for (int r = 0; r < 3; r++) x[v * 3 + r] = (double) c[r * 4] * px + (double) c[r * 4 + 1] * py + (double) c[r * 4 + 2] * pz + c[r * 4 + 3];
            back[v] = c;
        }
        if (!any) return 0f;
        float[] before = new float[n * 3], after = new float[n * 3];
        for (int v = 0; v < n; v++) for (int r = 0; r < 3; r++) before[v * 3 + r] = after[v * 3 + r] = buf.getFloat(v * stride + pos + 4 * r);
        double[] y = fit(t, x, faces, share, weld(x, before), n > BIG ? PASSES_BIG : PASSES);

        // back to the mesh's own space; the normals turn with the faces round them
        double far = 0;
        for (int v = 0; v < n; v++) {
            double dx = y[v * 3] - x[v * 3], dy = y[v * 3 + 1] - x[v * 3 + 1], dz = y[v * 3 + 2] - x[v * 3 + 2];
            double d = dx * dx + dy * dy + dz * dz;
            if (d == 0) continue;
            float[] ci = inverse(back[v]);
            if (ci == null) continue;
            for (int r = 0; r < 3; r++) after[v * 3 + r] += (float) (ci[r * 3] * dx + ci[r * 3 + 1] * dy + ci[r * 3 + 2] * dz);
            if (!Double.isFinite(d) || !Float.isFinite(after[v * 3] + after[v * 3 + 1] + after[v * 3 + 2])) throw new IllegalStateException("no usable numbers for a point");
            far = Math.max(far, d);
        }
        if (far == 0) return 0f;
        float[] turned = normal < 0 ? null : normals(before, after, faces, buf, stride, normal);
        for (int v = 0; v < n; v++) {
            int at = v * stride;
            for (int r = 0; r < 3; r++) {
                buf.putFloat(at + pos + 4 * r, after[v * 3 + r]);
                if (turned != null) buf.putFloat(at + normal + 4 * r, turned[v * 3 + r]);
            }
        }
        return (float) Math.sqrt(far);
    }

    /** the bones that say where a mesh lies as a whole (as MeshSpace: the first of these it has) */
    private static final String[] WHOLE = { "Bip01_Pelvis", "Bip01_Spine", "Bip01_Spine1", "Bip01_L_Thigh", "Bip01_R_Thigh",
            "Bip01_L_UpperArm", "Bip01_R_UpperArm", "Bip01_Neck" };

    private static int frameOf(Table t, String bone) {
        int b = KeepRoom.bodyBone(bone);
        if (b < 0) return -1;
        String s = FitTable.BONES[b].substring(6);
        if (s.equals("Pelvis") || s.equals("Spine") || s.equals("Spine1") || s.equals("Neck")) s = "trunk";
        for (int i = 0; i < t.frames.length; i++) if (t.frames[i].name.equals(s)) return i;
        return -1;
    }

    // ---------------- the fit (game space) ----------------

    /**
     * x: the points (n x 3), share[frame][point]: how much of a point's weight the trunk / a limb has (null: none),
     * weld: points with the same number are at the same place and go together, so seams stay closed.
     */
    static double[] fit(Table t, double[] x, int[] faces, float[][] share, int[] weld, int passes) {
        int n = x.length / 3, nf = t.frames.length;
        double[] y = x.clone(), p = new double[6];
        float[][] room = new float[nf][];
        for (int k = 0; k < nf; k++) {
            float[] w = share[k];
            if (w == null) continue;
            Frame f = t.frames[k];
            float most = 0f;
            for (float q : w) most = Math.max(most, q);
            if (most <= 0.02f) continue;
            room[k] = new float[n];
            for (int v = 0; v < n; v++) {
                if (w[v] <= 0f) continue;
                f.polar(x[v * 3], x[v * 3 + 1], x[v * 3 + 2], p);
                double r0 = f.at(f.game, p), d = f.at(f.other, p) - r0;
                if (d < 0) d = Math.max(d * IN, -IN_MAX);
                for (int r = 0; r < 3; r++) y[v * 3 + r] += w[v] * d * p[3 + r];
                room[k][v] = (float) (p[1] - r0);
            }
        }
        int groups = 0;
        for (int g : weld) groups = Math.max(groups, g + 1);
        long[] edges = edges(faces);
        int[][] vs = new int[nf][], es = new int[nf][], fs = new int[nf][];
        for (int k = 0; k < nf; k++) {
            if (room[k] == null) continue;
            boolean[] ok = new boolean[n];
            int[] l = new int[n];
            int c = 0;
            for (int v = 0; v < n; v++) {
                ok[v] = share[k][v] > 0.3f && room[k][v] > DEEP && room[k][v] < FAR;
                if (ok[v]) l[c++] = v;
            }
            vs[k] = Arrays.copyOf(l, c);
            l = new int[edges.length * 2];
            c = 0;
            for (long e : edges) {
                int a = (int) (e >>> 32), b = (int) e;
                if (ok[a] && ok[b]) {
                    l[c++] = a;
                    l[c++] = b;
                }
            }
            es[k] = Arrays.copyOf(l, c);
            l = new int[faces.length];
            c = 0;
            for (int i = 0; i + 2 < faces.length; i += 3) {
                if (ok[faces[i]] && ok[faces[i + 1]] && ok[faces[i + 2]]) {
                    l[c++] = faces[i];
                    l[c++] = faces[i + 1];
                    l[c++] = faces[i + 2];
                }
            }
            fs[k] = Arrays.copyOf(l, c);
        }
        double[] start = y.clone(), out = new double[n * 3], push = new double[groups * 3];
        float[] far = new float[groups];
        for (int pass = 0; pass < passes; pass++) {
            // after the first time round only edges and faces with a point pushed before: the others are as they were
            float[] last = pass == 0 ? null : far.clone();
            Arrays.fill(push, 0);
            Arrays.fill(far, 0f);
            for (int k = 0; k < nf; k++) {
                if (room[k] == null || vs[k].length == 0) continue;
                Frame f = t.frames[k];
                for (int v : vs[k]) {
                    f.polar(y[v * 3], y[v * 3 + 1], y[v * 3 + 2], p);
                    for (int r = 0; r < 3; r++) out[v * 3 + r] = p[3 + r];
                    under(f, p, room[k][v], weld, out, push, far, v, v, v);
                }
                for (int i = 0; i < es[k].length; i += 2) {
                    int a = es[k][i], b = es[k][i + 1];
                    if (last != null && last[weld[a]] == 0f && last[weld[b]] == 0f) continue;
                    float g = Math.min(room[k][a], room[k][b]);
                    for (int q = 1; q <= 3; q++) {
                        double u = q * 0.25, w = 1 - u;
                        f.polar(w * y[a * 3] + u * y[b * 3], w * y[a * 3 + 1] + u * y[b * 3 + 1], w * y[a * 3 + 2] + u * y[b * 3 + 2], p);
                        under(f, p, g, weld, out, push, far, a, b, b);
                    }
                }
                for (int i = 0; i < fs[k].length; i += 3) {
                    int a = fs[k][i], b = fs[k][i + 1], c = fs[k][i + 2];
                    if (last != null && last[weld[a]] == 0f && last[weld[b]] == 0f && last[weld[c]] == 0f) continue;
                    f.polar((y[a * 3] + y[b * 3] + y[c * 3]) / 3, (y[a * 3 + 1] + y[b * 3 + 1] + y[c * 3 + 1]) / 3, (y[a * 3 + 2] + y[b * 3 + 2] + y[c * 3 + 2]) / 3, p);
                    under(f, p, Math.min(room[k][a], Math.min(room[k][b], room[k][c])), weld, out, push, far, a, b, c);
                }
            }
            float most = 0f;
            for (float q : far) most = Math.max(most, q);
            if (most == 0f) break;
            for (int v = 0; v < n; v++) {
                if (far[weld[v]] == 0f) continue;
                int g = weld[v] * 3;
                double dx = y[v * 3] + push[g] - start[v * 3], dy = y[v * 3 + 1] + push[g + 1] - start[v * 3 + 1], dz = y[v * 3 + 2] + push[g + 2] - start[v * 3 + 2];
                double l = Math.sqrt(dx * dx + dy * dy + dz * dz), s = l > PUSH_ALL ? PUSH_ALL / l : 1;
                y[v * 3] = start[v * 3] + dx * s;
                y[v * 3 + 1] = start[v * 3 + 1] + dy * s;
                y[v * 3 + 2] = start[v * 3 + 2] + dz * s;
            }
            if (most < 0.0005f) break;
        }
        return y;
    }

    /** a place p of the cloth (room: its own on the game's body) too close to the other skin: its points a, b, c go out */
    private static void under(Frame f, double[] p, float room, int[] weld, double[] out, double[] push, float[] far, int a, int b, int c) {
        double low = f.at(f.skin, p) + OFF + ROOM * Math.max(0f, Math.min(ROOM_MAX, room)) - p[1];
        if (!(low > 0)) return;
        float l = (float) Math.min(low, PUSH);
        int v = a;
        for (int i = 0; i < 3; i++) {
            int g = weld[v];
            if (l > far[g]) {
                far[g] = l;
                for (int r = 0; r < 3; r++) push[g * 3 + r] = out[v * 3 + r] * l;
            }
            v = i == 0 ? b : c;
        }
    }

    /**
     * Points at the same place get the same number: the same in the file (raw), or within about 0.004 cm in the game's
     * space (x) - looked up on two grids half a step apart, as two points a hair apart can fall on both sides of a
     * grid's line.
     */
    static int[] weld(double[] x, float[] raw) {
        int n = x.length / 3;
        int[] up = new int[n];
        for (int v = 0; v < n; v++) up[v] = v;
        for (int way = 0; way < 3; way++) {
            Map<List<Long>, Integer> seen = new HashMap<>(n * 2);
            for (int v = 0; v < n; v++) {
                long[] k = new long[3];
                for (int r = 0; r < 3; r++) k[r] = way == 2 ? Float.floatToIntBits(raw[v * 3 + r] + 0f) : Math.round(x[v * 3 + r] / 2e-5 + way * 0.5);
                Integer i = seen.putIfAbsent(List.of(k[0], k[1], k[2]), v);
                if (i == null) continue;
                int a = top(up, i), b = top(up, v);
                up[Math.max(a, b)] = Math.min(a, b);
            }
        }
        int[] g = new int[n];
        int c = 0;
        for (int v = 0; v < n; v++) g[v] = top(up, v) == v ? c++ : g[top(up, v)];
        return g;
    }

    private static int top(int[] up, int v) {
        while (up[v] != v) v = up[v] = up[up[v]];
        return v;
    }

    private static <K> int number(Map<K, Integer> seen, K key) {
        Integer next = seen.size(), i = seen.putIfAbsent(key, next);
        return i == null ? next : i;
    }

    /** the faces' edges once each: the lower point's number in the upper half */
    private static long[] edges(int[] faces) {
        long[] e = new long[faces.length / 3 * 3];
        for (int i = 0; i + 2 < faces.length; i += 3) {
            for (int j = 0; j < 3; j++) {
                int a = faces[i + j], b = faces[i + (j + 1) % 3];
                e[i + j] = ((long) Math.min(a, b) << 32) | Math.max(a, b);
            }
        }
        Arrays.sort(e);
        int c = 0;
        for (int i = 0; i < e.length; i++) if (i == 0 || e[i] != e[i - 1]) e[c++] = e[i];
        return Arrays.copyOf(e, c);
    }

    /** each point's normal turned as the faces round it turned (points at one place with one normal together) */
    private static float[] normals(float[] a, float[] b, int[] faces, ByteBuffer buf, int stride, int normal) {
        int n = a.length / 3;
        int[] g = new int[n];
        Map<List<Integer>, Integer> seen = new HashMap<>(n * 2);
        float[] o = new float[n * 3];
        for (int v = 0; v < n; v++) {
            for (int r = 0; r < 3; r++) o[v * 3 + r] = buf.getFloat(v * stride + normal + 4 * r);
            g[v] = number(seen, List.of(Float.floatToIntBits(a[v * 3] + 0f), Float.floatToIntBits(a[v * 3 + 1] + 0f), Float.floatToIntBits(a[v * 3 + 2] + 0f),
                    Math.round(o[v * 3] * 8), Math.round(o[v * 3 + 1] * 8), Math.round(o[v * 3 + 2] * 8)));
        }
        double[] na = new double[seen.size() * 3], nb = new double[seen.size() * 3];
        for (int i = 0; i + 2 < faces.length; i += 3) {
            face(a, faces, i, na, g);
            face(b, faces, i, nb, g);
        }
        for (int v = 0; v < n; v++) {
            int k = g[v] * 3;
            double la = Math.sqrt(na[k] * na[k] + na[k + 1] * na[k + 1] + na[k + 2] * na[k + 2]);
            double lb = Math.sqrt(nb[k] * nb[k] + nb[k + 1] * nb[k + 1] + nb[k + 2] * nb[k + 2]);
            if (!(la > 0) || !(lb > 0)) continue;
            double ax = na[k] / la, ay = na[k + 1] / la, az = na[k + 2] / la, bx = nb[k] / lb, by = nb[k + 1] / lb, bz = nb[k + 2] / lb;
            double c = ax * bx + ay * by + az * bz;
            if (c < -0.5) continue;                              // folded over: as it was
            double vx = ay * bz - az * by, vy = az * bx - ax * bz, vz = ax * by - ay * bx;
            double x = o[v * 3], y = o[v * 3 + 1], z = o[v * 3 + 2];
            double wx = vy * z - vz * y, wy = vz * x - vx * z, wz = vx * y - vy * x, q = 1 / (1 + c);
            o[v * 3] = (float) (x + wx + q * (vy * wz - vz * wy));
            o[v * 3 + 1] = (float) (y + wy + q * (vz * wx - vx * wz));
            o[v * 3 + 2] = (float) (z + wz + q * (vx * wy - vy * wx));
        }
        return o;
    }

    private static void face(float[] p, int[] faces, int i, double[] n, int[] g) {
        int a = faces[i] * 3, b = faces[i + 1] * 3, c = faces[i + 2] * 3;
        double ux = p[b] - p[a], uy = p[b + 1] - p[a + 1], uz = p[b + 2] - p[a + 2], vx = p[c] - p[a], vy = p[c + 1] - p[a + 1], vz = p[c + 2] - p[a + 2];
        double x = uy * vz - uz * vy, y = uz * vx - ux * vz, z = ux * vy - uy * vx;
        for (int j = 0; j < 3; j++) {
            int k = g[faces[i + j]] * 3;
            n[k] += x;
            n[k + 1] += y;
            n[k + 2] += z;
        }
    }

    // ---------------- reading the game's classes ----------------

    private static float[] matrix(Object m) throws Exception {
        FloatBuffer b = FloatBuffer.allocate(16);
        mStore.invoke(m, b);
        return b.array();
    }

    private static boolean identity(float[] m) {
        for (int i = 0; i < 16; i++) if (Math.abs(m[i] - (i % 5 == 0 ? 1f : 0f)) > 1e-6f) return false;
        return true;
    }

    private static float[] affine(float[] m, boolean cols) {
        float[] o = new float[12];
        for (int r = 0; r < 3; r++) for (int c = 0; c < 4; c++) o[r * 4 + c] = cols ? m[c * 4 + r] : m[r * 4 + c];
        return o;
    }

    /** the inverse of m's linear part (9 floats), or null; not MeshSpace.inverse: a mesh 100 times the game's size has a
     *  determinant of 1e-6, one 1000 times 1e-9 - judged against its own scale here */
    private static float[] inverse(float[] m) {
        double a = m[0], b = m[1], c = m[2], d = m[4], e = m[5], f = m[6], g = m[8], h = m[9], i = m[10];
        double p = e * i - f * h, q = f * g - d * i, r = d * h - e * g, det = a * p + b * q + c * r;
        double s = Math.sqrt((a * a + b * b + c * c + d * d + e * e + f * f + g * g + h * h + i * i) / 3);
        if (!(Math.abs(det) > 1e-3 * s * s * s)) return null;
        return new float[]{ (float) (p / det), (float) ((c * h - b * i) / det), (float) ((b * f - c * e) / det), (float) (q / det), (float) ((a * i - c * g) / det),
                (float) ((c * d - a * f) / det), (float) (r / det), (float) ((b * g - a * h) / det), (float) ((a * e - b * d) / det) };
    }

    /** where this kind of element starts in a vertex (bytes), or -1 */
    private static int element(Object format, String type) throws Exception {
        for (int i = 0, n = (Integer) mNumElements.invoke(format); i < n; i++) {
            Object e = mGetElement.invoke(format, i);
            if (e != null && String.valueOf(fType.get(e)).equals(type)) return fOffset.getInt(e);
        }
        return -1;
    }

    private static void init(Object scene) throws Exception {
        fSkinned = field(scene.getClass(), "skinnedMesh");
        Class<?> sm = fSkinned.getType();
        fVertices = field(sm, "vertices");
        fElements = field(sm, "elements");
        fSkeleton = field(sm, "skeleton");
        fIndices = field(fSkeleton.getType(), "boneIndices");
        fOffsets = field(fSkeleton.getType(), "skinOffsetMatrices");
        Class<?> va = fVertices.getType();
        fNum = field(va, "numVertices");
        fBuffer = field(va, "buffer");
        fFormat = field(va, "format");
        fStride = field(fFormat.getType(), "stride");
        mNumElements = fFormat.getType().getMethod("getNumElements");
        mGetElement = fFormat.getType().getMethod("getElement", int.class);
        fOffset = field(mGetElement.getReturnType(), "byteOffset");
        fType = field(mGetElement.getReturnType(), "type");
        ClassLoader cl = scene.getClass().getClassLoader();
        mStore = Class.forName("org.lwjgl.util.vector.Matrix4f", false, cl).getMethod("store", FloatBuffer.class);
        getPath = Class.forName("zombie.asset.Asset", false, cl).getMethod("getPath");
        pathGetPath = Class.forName("zombie.asset.AssetPath", false, cl).getMethod("getPath");
        ready = true;
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
