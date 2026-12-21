package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Clothes Real Body Shape has no data for, on the player: another mod's own 3D clothes (clothing mods' pieces) kept
 * their original size on a fat or thin character. The mod reshapes the game's clothes (and those it has data for)
 * piece by piece; for the rest this does what Fit does for zombie clothes, roughly: each bone's skinning matrix gets
 * the bind-space affine map that takes the vanilla body to the player's body around that bone, mixed from
 * PlayerFitTable (one table per shape parameter, fitted offline by rough_clothes.py) with the player's parameters.
 * The shape is the one the mod last built the body files for (~/Zomboid/Lua/RealBodyShape_built.txt); the mod writes
 * ~/Zomboid/Lua/RealBodyShape_fit.txt when a game starts: rough=1/0, female=0 when women keep another mod's body,
 * and known=<model> for every model it has data for (those are left alone, they already have the shape); while
 * Tomb's Player Body is worn, tomb= / tombgain= lines carry the Tomb add-on's own table (in the game's frame), used
 * instead of PlayerFitTable for every piece then.
 * A fit file older than this game session means the mod is off: nothing is done then.
 * Only players wearing the game's shared body (not another mod's body, e.g. a child's), not beards. Hair gets only the
 * head's hair map, for a woman whose HD head is another shape than the game's (Head.hairFit; 2026-12-01).
 */
final class PlayerFit {
    static final String CONFIG = "RealBodyShape_fit.txt", STAMP = "RealBodyShape_built.txt";
    private static final float[] IDENTITY = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0 };

    private static volatile boolean failed, ready;
    private static Method apCharacter, chrFemale, chrAnimal, chrGetModel;
    private static Class<?> playerClass;
    private static Field fInstModel, fModelMesh, fMeshSkinning;
    private static Field fBoneIndices, fFemaleBody, fMaleBody;
    private static Object modelManager;

    // what the files say
    private static volatile boolean on, femaleOn = true, maleOn = true;
    /** RealBodyShape_HD draws the body (hd=1): add what its rounder skin needs on top (PlayerFitTableHD) */
    private static volatile boolean hdOn;
    /**
     * Tomb's Player Body is worn: it grows otherwise than the game's body PlayerFitTable is fitted to (a woman's calves
     * and thighs with its fill morph), so the Tomb add-on brings a table of its own, fitted to Tomb's body and its skin
     * weights (rough_tomb.py), passed on by the mod in the fit file as tomb=Female|Male key bone 12 numbers and
     * tombgain=amount,gain,... (the fill morph's gain). Used for every piece while Tomb's body is worn. [sex][TOMB_KEYS][bone],
     * a sex without rows keeps PlayerFitTable.
     */
    private static volatile float[][][][] tomb = new float[2][][][];
    private static volatile float[] tombGain;
    private static final String[] TOMB_KEYS = tombKeys();
    /**
     * A piece keeps its own room on Tomb's body (KeepRoom, 2026-12-04): the add-on's plain rows (tombplain=, as tomb=:
     * the skin as it grows, no extra push; keys without them use tomb='s), the body's profile round each bone
     * (tombprof=) and tombkeep=g,lo,hi (cm: how far beyond the skin a bone's map still grows a point; a bone whose closest
     * quarter of points sits lo .. hi off the skin goes over to the plain rows). All three, or the table as before.
     */
    private static volatile float[][][][] tombPlain = new float[2][][][];
    private static volatile KeepRoom.Profile[][] tombProf = new KeepRoom.Profile[2][];
    private static volatile float[] tombKeep;
    private static volatile int keepVersion;
    /** SkinningData -> {Integer keepVersion * 2 + sex, KeepRoom.Keep or NO_KEEP} */
    private static final Map<Object, Object[]> keepCache = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Object NO_KEEP = new Object(), KEEP_LATER = new Object();
    private static int keepLogs;
    private static volatile Set<String> known = Collections.emptySet();
    /** models never fitted, roughly or (zombies) by Fit: RealBodyShape.ROUGH.skip, a whole path or its last parts */
    private static volatile Set<String> skip = Collections.emptySet();
    private static volatile float[] params = new float[PlayerFitTable.KEYS.length];
    /** the shape's amount (the mod's stamp), also when the water body takes fat / thin out of params */
    private static volatile float amount;

    static float amountNow() {
        return amount;
    }

    /** the current values of some shape keys (PlayerFitTable.KEYS names; 0 for one it has not) */
    static float[] values(String[] keys) {
        float[] p = params, out = new float[keys.length];
        for (int i = 0; i < keys.length; i++) {
            int j = indexOf(PlayerFitTable.KEYS, keys[i]);
            out[i] = j >= 0 && j < p.length ? p[j] : 0f;
        }
        return out;
    }
    /**
     * Room in clothes (2026-11-20, Options > Mods > Real Body Shape): cm over each part (Allowance.REGIONS), the set of
     * the body worn as the mod writes it: allow= numbers. Every piece the player wears takes it - the ones the mod has
     * its data for too, and other mods' pieces even with the rough fit off. Asked after skin of Tomb's body showed
     * through clothes made for the game's body.
     */
    private static volatile float[] allowCm = new float[Allowance.REGIONS.length];
    /**
     * Tops over trousers or a skirt (user, 2026-11-20): the outer tops worn over a bottom (sweaters, jackets, coats,
     * vests: after it in the game's order of body locations) take the bottom's room over the lower parts on top of their
     * own, so they stay over the bottom it moved out. The mod writes allowover= (cm: the lower parts' room while trousers,
     * shorts, a skirt, a dress or a suit is worn; with underwear only or nothing below, not written) and over= the model
     * of each such top. Shirts under the bottom (tucked in) are not on the list.
     */
    private static volatile float[] overCm = new float[Allowance.REGIONS.length];
    private static volatile Set<String> over = Collections.emptySet();
    /**
     * Rigid pieces the mod knows (rigid=model|x,y,z|bone, user 2026-11-20: "กระติกไม่ขยาย", like the holsters): the room
     * moves the whole piece by the move of one point (the canteen's bottle, bind space) under its main bone - the
     * same move for every bone, so the bottle and its strap keep their size. {x, y, z, bone index}
     */
    private static volatile Map<String, float[]> anchors = Collections.emptyMap();
    /** the bottoms worn (bottom=): the extra is added only when one of them takes room itself */
    private static volatile Set<String> bottoms = Collections.emptySet();
    /**
     * Clothes made for the body worn take no room (user, 2026-11-20: the Tomb clothes already fitted to Tomb's body):
     * fits= the Tomb add-ons' models (while Tomb's body is worn), and the files of Tomb's own mods (tombMade) while
     * Tomb's table is in use. A top over a bottom that the room moved out still takes its room and the extra.
     */
    private static volatile Set<String> fits = Collections.emptySet();
    /**
     * A single piece's extra room (user, 2026-11-20: a Frockin' short skirt still showed skin at the front of the thigh
     * with the thighs at 30 mm, other clothes fine at 14-15 - the skirt is tied mostly to the pelvis there, the skin to
     * the thigh, which swings in the idle stance; 2026-11-21 "แล้ว + ไปจากค่ากลาง ... ไม่มีก็ไม่ต้องบวก"): piece=model|cm,...
     * (Allowance.REGIONS order) from the right-click window on a worn piece, the body worn's set. That model takes the
     * body's room (allow=) PLUS these; a piece made for the body worn takes only these; a top over a moved bottom still
     * gets the over-extra on top.
     */
    private static volatile Map<String, float[]> pieceCm = Collections.emptyMap();
    /**
     * The gear over the clothes (the ALICE webbing, fanny packs, the ammo strap, a canteen, a shoulder holster: gear=
     * models) takes gearroom= (cm): the most of what every other piece worn takes, part by part - the mod works it out
     * (RealBodyShapeStyle.lua roomGear; user, 2026-11-21: by how far all the clothes under it moved out). Its own extra
     * (piece=) on top; no body's room, no over-extra besides. null: no such line.
     */
    private static volatile float[] gearCm = null;
    private static volatile Set<String> gear = Collections.emptySet();
    /**
     * The gear over other mods' clothes on Tomb's body (user, 2026-12-06: the chest rig and the canteen sank into another
     * mod's open flannel at 130 kg - gearroom= counts only the room in clothes, not how far a piece the mod never measured
     * hangs off the skin). gearunder= the models worn under the gear; for those this file keeps how far they reach off
     * the skin now (KeepRoom.reach, their points with their maps at the weight now); the gear goes out to clear that by
     * GEAR_MARGIN, by how far it sits off the skin itself: its own points (another mod's gear), gearown= (cm by
     * Allowance.REGIONS, -1 unknown: the mod measured it when it built it), or its anchor (a rigid canteen).
     */
    private static volatile Set<String> gearUnder = Collections.emptySet();
    private static volatile Map<String, float[]> gearOwn = Collections.emptyMap();
    /** model -> {Integer version * 2 + sex, float[] reach by FitTable.BONES (cm off the skin now, NaN unknown)} */
    private static final Map<String, Object[]> reachOf = new java.util.concurrent.ConcurrentHashMap<>();
    /** bumped when a piece's reach changes: the gear's maps are worked out again */
    private static volatile int reachGen;
    /** SkinningData -> {KeepRoom.Cloud, float[] space} of a piece analysed by keepFor (for its reach) */
    private static final Map<Object, Object[]> keepSrc = Collections.synchronizedMap(new WeakHashMap<>());
    static final float GEAR_MARGIN = 0.3f;
    /**
     * A negative room (a piece's own extra, right-click, -30 .. +50 mm) pulls the piece in at most to FLOOR_MARGIN off
     * the skin, by how far its closest quarter of points sits off it (user, 2026-12-06: -30 mm on a jacket's arms took the
     * sleeves 1.5-2 cm into the arm, and with the skin hidden under the jacket the arms looked thin). Where that is known:
     * other mods' pieces on Tomb's body (their points), the gear by gearown=.
     */
    static final float FLOOR_MARGIN = 0.3f;
    private static int floorLogs, gearLogs;
    /** armroom= (cm): the clothes under a hanging arm, for ArmSpread (RealBodyShapeStyle.lua armRoom); 0 without */
    private static volatile float armRoomCm;

    static float armRoomNow() {
        return armRoomCm;
    }

    /** Tomb's body worn (its table given: tomb= rows) */
    static boolean tombNow() {
        float[][][][] t = tomb;
        return t != null && (t[0] != null || t[1] != null);
    }

    /** Tomb's body worn by this sex (0 women, 1 men): its clothes are fitted Tomb's way (Bones leaves it alone) */
    static boolean tombFor(int sex) {
        float[][][][] t = tomb;
        return t != null && sex >= 0 && sex < t.length && t[sex] != null;
    }

    /** this piece keeps its fit: made for the body worn */
    private static boolean madeForBody(String path, int sex) {
        if (path == null) return false;
        if (fits.contains(path)) return true;
        return tomb[sex] != null && tombMade(path);
    }

    /**
     * Pieces that hide the whole body under them (the masks Torso to RightFoot: Anthro Survivors' fur bodies, a character
     * skin) are the skin there: they follow the body (the rough fit) but take no room in clothes besides their own extra,
     * so the room moves the clothes over them out (user 2026-12-04: the room on the thighs pushed a fur body's thighs
     * out with the clothes over it, so the fur still came through). None of the game's clothes hides all of it. The
     * normalised models of every such clothing item, from the item scripts (ClothingItem.masks); gathered again (at most
     * every 2 s) when a model not on the list is asked for, which is then not asked again for 30 s.
     */
    private static volatile Set<String> suits = Collections.emptySet();
    private static volatile long suitsAt;
    private static volatile boolean suitsFailed;
    private static int suitErrors;
    private static Method smAllItems, itemClothing, ciModel, ciAltModel;
    private static Field ciMasks;
    private static Object scriptManager;
    private static final Map<String, Long> notSuit = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * How a body worn as clothes grows: the plain rows (how the body itself grows, no room for clothes: PlayerFitTable
     * Plain, Tomb's plain rows) x SUIT_GROW where a key makes the body bigger, x SUIT_SHRINK where it makes it smaller.
     * The clothes painted on the body under it (a shirt, a skirt, socks) show only where the body is outside the fur,
     * so the fur must not grow past the body (user 2026-12-04: a rabbit fur came out through the flannel, the skirt and
     * the socks after the body shape sliders). The clothes' table (boost 1.2, emph 3) put half the torso's fur outside
     * the body; the plain rows still 15-29% (a per-bone map cannot follow the body exactly). Offline (scratchpad
     * furfit/furfit.py, the body's own points as the fur, both sexes, 50-130 kg, sliders at their ends): plain
     * x0.7 / x1.5 leaves 0-9% of the torso and 0-7% of the thighs outside, the arms none (calves up to 20% at 130 kg).
     * The body under it is hidden: a fur a little inside it shows nothing.
     */
    static final float SUIT_GROW = 0.7f, SUIT_SHRINK = 1.5f;

    /**
     * a body suit's map for bone b (12 floats, onto a: the identity) from the parameters p by keys; false when no key
     * moves it. plain: per key and bone, or null (then the table's row)
     */
    static boolean suitMap(float[] a, float[][][] table, float[][][] plain, float[] p, int b, int sex, String[] keys) {
        boolean any = false;
        for (int k = 0; k < p.length && k < table.length; k++) {
            if (p[k] == 0f || table[k] == null || b >= table[k].length || table[k][b] == null) continue;
            float[] d = plain != null && k < plain.length && plain[k] != null && b < plain[k].length && plain[k][b] != null
                    ? plain[k][b] : table[k][b];
            float s = grows(k < keys.length ? keys[k] : "", p[k], sex) ? SUIT_GROW : SUIT_SHRINK;
            for (int j = 0; j < 12; j++) a[j] += s * p[k] * d[j];
            any = true;
        }
        return any;
    }

    /**
     * does key at value v make the body bigger: thin no; a weight knot (w1..) when its amount is above the game
     * model's; the rest when v is above 0
     */
    static boolean grows(String key, float v, int sex) {
        if (key.equals("thin")) return false;
        if (key.length() >= 2 && key.charAt(0) == 'w' && Character.isDigit(key.charAt(1))) {
            int s = Math.max(0, Math.min(sex, PlayerFitTable.KNOTS.length - 1));
            try {
                int i = Integer.parseInt(key.substring(1)) - 1;
                if (PlayerFitTable.KNOTS.length > 0 && i >= 0 && i < PlayerFitTable.KNOTS[s].length) {
                    float zero = PlayerFitTable.ZERO.length > s ? PlayerFitTable.ZERO[s] : 0f;
                    return PlayerFitTable.KNOTS[s][i] > zero;
                }
            } catch (NumberFormatException ignored) {
                // not a knot after all
            }
        }
        return v > 0f;
    }

    /** the rough fit's map for matrix i of this piece as last worked out (its own space), or null: Tail swings a tail
     *  about its joint where this map moved it */
    static float[] cachedMap(Object data, int i) {
        Object[] c = data == null ? null : mapsCache.get(data);
        float[][] m = c == null ? null : (float[][]) c[1];
        return m != null && i >= 0 && i < m.length ? m[i] : null;
    }

    /** a piece without the mod's data that hides the whole body: worn as the skin, no room in clothes */
    static boolean bodySuit(String path) {
        if (path == null || suitsFailed || known.contains(path)) return false;
        if (suits.contains(path)) return true;
        long now = System.nanoTime();
        Long until = notSuit.get(path);
        if (until != null && now < until) return false;
        if (now >= suitsAt) {
            suitsAt = now + 2_000_000_000L;
            gatherSuits();
        }
        if (suits.contains(path)) return true;
        notSuit.put(path, now + 30_000_000_000L);
        return false;
    }

    private static synchronized void gatherSuits() {
        if (suitsFailed) return;
        try {
            if (smAllItems == null) {
                ClassLoader cl = PlayerFit.class.getClassLoader();
                Class<?> sm = Class.forName("zombie.scripting.ScriptManager", false, cl);
                Class<?> item = Class.forName("zombie.scripting.objects.Item", false, cl);
                Class<?> ci = Class.forName("zombie.core.skinnedmodel.population.ClothingItem", false, cl);
                itemClothing = item.getMethod("getClothingItemAsset");
                ciModel = ci.getMethod("getModel", boolean.class);
                ciAltModel = ci.getMethod("getAltModel", boolean.class);
                ciMasks = ci.getField("masks");
                scriptManager = sm.getField("instance").get(null);
                smAllItems = sm.getMethod("getAllItems");
            }
        } catch (Throwable e) {
            suitsFailed = true;
            RBSHook.warn("rough fit: cannot read the clothing items' masks, bodies worn as clothes take the room in clothes like any piece: " + e);
            return;
        }
        try {
            Object list = smAllItems.invoke(scriptManager);
            if (!(list instanceof java.util.Collection)) return;
            Set<String> out = new HashSet<>();
            for (Object it : new java.util.ArrayList<Object>((java.util.Collection<?>) list)) {
                Object c = it == null ? null : itemClothing.invoke(it);
                if (c == null) continue;
                Object m = ciMasks.get(c);
                if (!(m instanceof java.util.Collection) || !hidesAll((java.util.Collection<?>) m)) continue;
                for (Method g : new Method[]{ ciModel, ciAltModel }) {
                    for (boolean fem : new boolean[]{ true, false }) {
                        Object s = g.invoke(c, fem);
                        if (s instanceof String && !((String) s).isEmpty()) out.add(MeshInfo.norm((String) s));
                    }
                }
            }
            if (!out.equals(suits)) {
                suits = Collections.unmodifiableSet(out);
                RBSHook.log("rough fit: " + out.size() + " model(s) hide the whole body under them (bodies worn as clothes) - they follow the body (a little under it), no room in clothes");
            }
        } catch (Throwable e) {
            if (suitErrors++ < 3) RBSHook.warn("rough fit: reading the clothing items' masks: " + e + " - tried again later");
        }
    }

    /** the masks Torso (1) to RightFoot (10) all there (CharacterMask.Part order; the head may show: a hood, a face) */
    static boolean hidesAll(java.util.Collection<?> masks) {
        boolean[] has = new boolean[11];
        for (Object o : masks) {
            if (o instanceof Integer) {
                int i = (Integer) o;
                if (i >= 1 && i <= 10) has[i] = true;
            }
        }
        for (int i = 1; i <= 10; i++) if (!has[i]) return false;
        return true;
    }

    /** the body's room plus this piece's extra (piece=), or the body's alone when it has none */
    static float[] roomOf(float[] body, float[] own) {
        if (own == null) return body;
        float[] r = body.clone();
        for (int i = 0; i < r.length && i < own.length; i++) r[i] += own[i];
        return r;
    }

    /** any room in clothes at all: the body's, or some piece's own */
    private static boolean roomAny() {
        return Allowance.any(allowCm) || !pieceCm.isEmpty() || (gearCm != null && Allowance.any(gearCm));
    }

    /**
     * some bottom worn takes the body's room (one not made for the body worn): the tops over it need the extra. A
     * bottom's own extra (piece=) does not count: it is for that piece alone (user, 2026-11-21)
     */
    private static boolean bottomMoved(int sex) {
        for (String b : bottoms) if (!madeForBody(b, sex)) return true;
        return false;
    }
    private static volatile int version;
    private static volatile long nextCheck;
    private static long cfgMtime = -1, stampMtime = -1, liveSince;

    /** SkinningData -> {Integer 1 = fit roughly / 0 = leave / -1 = not found yet, Long retry at} */
    private static final Map<Object, Object[]> pieces = Collections.synchronizedMap(new WeakHashMap<>());
    /** SkinningData -> {Integer version*2+sex, float[][] maps by matrix index or null} */
    private static final Map<Object, Object[]> mapsCache = Collections.synchronizedMap(new WeakHashMap<>());
    private static int logs, fitted, errors, pieceErrors;
    private static long summaryAt;

    private PlayerFit() {}

    // ---------------- hook (called from RBSHook.afterSkinTransforms after Fit) ----------------

    static void apply(Object player, Object data, Object t) {
        if (failed || data == null || t == null) return;
        try {
            fit(player, data, t);
        } catch (Throwable e) {
            if (++errors >= 30) {
                failed = true;
                RBSHook.warn("rough fit switched off after repeated errors: " + e);
            } else if (errors == 1) RBSHook.warn("rough fit: " + e);
        }
    }

    private static void fit(Object player, Object data, Object t) throws Exception {
        if (!ready) init();
        if (failed) return;
        if (System.nanoTime() >= nextCheck) load();
        boolean anthro = AddOns.anthro();                     // bodies worn as clothes follow the body (alone)
        if (!on && !anthro && !roomAny() && !(hdOn && Head.hairFit() != null)) return;
        Object chr = apCharacter.invoke(player);
        boolean female;
        Object inst;
        if (chr == null) {
            // a UI preview of the player (the character info window): an AnimatedModel showing that character
            Object am = previews.get(player);
            if (am == null) return;
            if (!previewOfPlayer(am)) return;
            female = (Boolean) amFemale.invoke(am);
            inst = fAmInstance.get(am);
        } else {
            if (!playerClass.isInstance(chr) || (Boolean) chrAnimal.invoke(chr)) return;
            female = (Boolean) chrFemale.invoke(chr);
            inst = chrGetModel.invoke(chr);
        }
        if (female ? !femaleOn : !maleOn) return;
        if (inst == null) return;
        Object body = fInstModel.get(inst);
        if (body == null || body != (female ? fFemaleBody : fMaleBody).get(modelManager)) return;   // another mod's body
        Object bodyMesh = fModelMesh.get(body);
        Object bodyData = bodyMesh == null ? null : fMeshSkinning.get(bodyMesh);
        if (bodyData == null || bodyData == data) return;      // still loading, or the body itself (it has the shape)
        int kind = kind(player, data);
        if (kind == HAIR) {
            float[] hf = female && hdOn ? Head.hairFit() : null;
            if (hf == null || !Fit.ensureReady() || !Fit.ensureLayout(t)) return;
            float[][] maps = hairMaps(player, data, hf);
            if (maps != null && Fit.applyMaps(t, maps)) summary();
            return;
        }
        if (kind == 0) return;
        // the rough fit: other mods' pieces, with its mod on; with only the Anthro add-on, bodies worn as clothes (mapsFor)
        boolean table = kind == 1 && (on || anthro);
        if (!table && !roomAny()) return;                      // else only the room in clothes, when there is any
        if (!Fit.ensureReady() || !Fit.ensureLayout(t)) return;
        float[][] maps;
        try {
            maps = mapsFor(player, data, female ? 0 : 1, table);
        } catch (Throwable e) {
            // this piece stays as it is (until the mod's files change), the others go on: one odd piece of another
            // mod must not count towards switching the whole rough fit off
            pieces.put(data, new Object[]{ 0, Long.MAX_VALUE });
            if (pieceErrors++ < 10) {
                String what;
                try {
                    what = MeshInfo.path(player, data);
                } catch (Throwable ignored) {
                    what = "a piece";
                }
                RBSHook.warn("rough fit: " + what + ": " + e + " - left as it is");
            }
            return;
        }
        if (maps == null) return;
        if (Fit.applyMaps(t, maps)) summary();
    }

    // ---------------- which pieces ----------------

    /** a hair mesh (kind): the head's hair map only, never the tables or the room in clothes */
    static final int HAIR = 3;
    /** hair SkinningData -> {Integer Head.hairGeneration(), float[][] maps (empty: left as it is)} */
    private static final Map<Object, Object[]> hairCache = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The hair's maps: the head's one map (Head.hairFit, in the body's bind space) for every bone the hair is skinned
     * to (it moves as one piece: a pony tail's end tied to the spine moves with the rest), taken to the mesh's own space
     * by MeshSpace (through each bone's offset: the hair's are the game head's, the body's the HD head's). null: not
     * yet (try again).
     */
    @SuppressWarnings("unchecked")
    private static float[][] hairMaps(Object player, Object data, float[] hf) throws Exception {
        int gen = Head.hairGeneration();
        Object[] c = hairCache.get(data);
        if (c != null && (Integer) c[0] == gen) {
            float[][] m = (float[][]) c[1];
            return m.length == 0 ? null : m;
        }
        Map<String, Integer> names = (Map<String, Integer>) fBoneIndices.get(data);
        if (names == null) return null;
        int max = -1;
        for (Integer idx : names.values()) if (idx != null) max = Math.max(max, idx);
        if (max < 0) return null;
        float[][] m = new float[max + 1][];
        for (Integer idx : names.values()) if (idx != null && idx >= 0) m[idx] = hf;
        String path = MeshInfo.path(player, data);
        m = MeshSpace.convert(player, data, m, "hair fit: " + path, MeshInfo.box(player, data));
        if (m == null) return null;                              // not yet
        hairCache.put(data, new Object[]{ gen, m });
        if (hairLogs++ < 8) RBSHook.log("hair fit: " + path + (m.length == 0 ? ": left as it is" : ": fitted to the head's shape"));
        return m.length == 0 ? null : m;
    }

    private static int hairLogs;

    /** 1 = fitted roughly (+ the room in clothes), 2 = the mod has its data (the room in clothes only), HAIR = hair,
     *  0 = left as it is */
    private static int kind(Object player, Object data) throws Exception {
        long now = System.nanoTime();
        Object[] e = pieces.get(data);
        if (e != null && ((Integer) e[0] >= 0 || now < (Long) e[1])) return Math.max((Integer) e[0], 0);
        String path = MeshInfo.path(player, data);
        int kind;
        String why;
        if (path == null) {
            kind = -1;
            why = null;
        } else if (path.contains("beard")) {
            kind = 0;
            why = "a beard, left as it is";
        } else if (path.contains("hair")) {
            kind = HAIR;
            why = "hair - fitted to the head when a woman's head of another shape is worn (RealBodyShape_HD), else left as it is";
        } else if (path.endsWith("_lhand") || path.endsWith("_rhand")) {
            kind = 0;
            why = "a bag carried in the hand, left as it is";
        } else if (skipped(path)) {
            kind = 0;
            why = "on the skip list (RealBodyShape.ROUGH.skip), left as it is";
        } else if (known.contains(path) && otherModel(path) == null) {
            kind = 2;
            why = "the mod has its data";
        } else if (known.contains(path)) {
            // the game loads <name>.fbx / .glb before <name>.x: another mod's file of that name (Tomb's Player Body -
            // Compatibility's trousers, shorts and skirt for Tomb's body) is what is worn, never the .x the mod reshapes
            kind = 1;
            why = "another mod's file is worn instead of the one the mod reshapes (" + otherModel(path) + ") - fitted roughly";
        } else {
            kind = 1;
            why = "no data - fitted roughly";
        }
        if (kind == 1 && tombMade(path)) why += " (made for Tomb's body)";
        if (kind == 1 && bodySuit(path)) why += ", hides the whole body: worn as the skin (the body's own growth x" + SUIT_GROW + ", a little under it), no room in clothes";
        if (kind == 1 && tight(path)) why += ", worn tight: fitted closer (x" + TIGHT + ")";
        pieces.put(data, new Object[]{ kind, now + 3_000_000_000L });
        if (why != null && logs < 24) {
            logs++;
            RBSHook.log("rough fit: " + path + ": " + why);
        }
        return Math.max(kind, 0);
    }

    /** on the mod's skip list: the whole normalised path, or its last parts ("skirt_long_f", "skirts_long/skirt_long_f") */
    static boolean skipped(String path) {
        if (path == null) return false;
        for (String s : skip) {
            if (path.equals(s) || path.endsWith("/" + s)) return true;
        }
        return false;
    }

    /** path -> the file the game loads for it (forward slashes), "" when it cannot be told */
    private static final Map<String, String> files = new java.util.concurrent.ConcurrentHashMap<>();
    private static Object fileSystem;
    private static Method fsGetString;

    /**
     * The file the game loads for this model: it tries .fbx, then .glb, then .x (FileTask_AbstractLoadModel
     * .checkExtensionType), each through the mods' files first (ZomboidFileSystem.getString). Null when none is found or
     * the game cannot be asked.
     */
    static String modelFile(String path) {
        if (path == null || fsGetString == null) return null;
        String v = files.get(path);
        if (v == null) {
            v = "";
            for (String ext : new String[]{ ".fbx", ".glb", ".x" }) {
                try {
                    Object r = fsGetString.invoke(fileSystem, "media/models_X/" + path + ext);
                    if (!(r instanceof String)) continue;
                    java.io.File f = new java.io.File((String) r);
                    if (!f.isFile()) continue;
                    v = f.getAbsolutePath().replace('\\', '/');
                    break;
                } catch (Throwable ignored) {
                    // cannot tell: treated as before (the mod's own file, the game body's table)
                }
            }
            files.put(path, v);
        }
        return v.isEmpty() ? null : v;
    }

    /**
     * Another mod's .fbx / .glb of this model, which the game loads instead of the .x the mod reshapes, or null. A file
     * in one of this mod's own folders (RealBodyShape...) is ours: the Tomb add-ons write their .fbx pieces there.
     */
    static String otherModel(String path) {
        String f = modelFile(path);
        if (f == null) return null;
        String low = f.toLowerCase(Locale.ROOT);
        if (low.endsWith(".x") || low.matches(".*/realbodyshape[^/]*/.*")) return null;
        return f;
    }

    /**
     * A piece made for Tomb's Player Body: its file is in one of Tomb's mods (Tomb's Player Body - Compatability, its
     * Boots Expanded parts...): said in the log (every piece follows Tomb's own table while Tomb's body is worn).
     */
    static boolean tombMade(String path) {
        String f = modelFile(path);
        return f != null && f.toLowerCase(Locale.ROOT).contains("/tomb's player body");
    }

    /** the mod has its own data for this model (its files already have the shape) */
    static boolean known(String path) {
        return path != null && known.contains(path);
    }

    /** the files read again when due (for Fit: the skip list and the known models also hold for zombies) */
    static void refresh() {
        if (!ready) init();
        if (!failed && System.nanoTime() >= nextCheck) load();
    }

    // ---------------- maps ----------------

    @SuppressWarnings("unchecked")
    private static float[][] mapsFor(Object player, Object data, int sex, boolean useTable) throws Exception {
        int key = version * 8 + (on ? 4 : 0) + sex * 2 + (useTable ? 1 : 0);
        Object[] c = mapsCache.get(data);
        // (the gear's: also until what the pieces under it reach changes - c[3], the reachGen it used)
        if (c != null && (Integer) c[0] == key && System.nanoTime() < (Long) c[2]
                && (c.length < 4 || c[3] == null || (Integer) c[3] == reachGen)) return (float[][]) c[1];
        int genUsed = reachGen;
        // Tomb's body worn (the mod sends its table only then): Tomb's own table for every piece - the ones made for
        // Tomb's body and the ones made on the game's body alike follow how Tomb's body grows (offline, a 115 kg
        // woman: the game's trousers 104 skin points out with the game body's table, 26 with Tomb's; Compatibility's
        // long shorts 93 / 10 - rough_tomb.py, 2026-11-18)
        float[][][] tombTable = tomb[sex];
        float[][][] table = tombTable != null ? tombTable : PlayerFitTable.DELTA[sex];
        float[] p = params;
        if (tombTable != null) {                                  // its keys: PlayerFitTable.KEYS, then fill
            float[] q = new float[TOMB_KEYS.length];
            System.arraycopy(p, 0, q, 0, Math.min(p.length, q.length));
            q[TOMB_KEYS.length - 1] = gain(tombGain, p[0] - p[1]);
            p = q;
        }
        // a small piece worn tight (a belt, a holster...) gets less of the tables' room
        String path = MeshInfo.path(player, data);
        boolean hung = hung(path);                               // a helmet hung on the belt: moved whole, below
        float f = tight(path) && !hung ? TIGHT : 1f;
        // a body worn as clothes (a fur body): the body's own growth, a little under it (suitMap)
        boolean suit = useTable && bodySuit(path);
        if (useTable && !on && !suit) useTable = false;          // only the Anthro add-on: other pieces keep their size
        float[][][] suitRows = !suit ? null : tombTable != null ? tombPlain[sex]
                : sex < PlayerFitTablePlain.DELTA.length ? PlayerFitTablePlain.DELTA[sex] : null;
        String[] keyNames = tombTable != null ? TOMB_KEYS : PlayerFitTable.KEYS;
        // on Tomb's body a piece keeps its own room (KeepRoom): its maps per bone, worked out once from its points
        KeepRoom.Keep keep = null;
        boolean keepLater = false;
        float[][][] plain = tombPlain[sex];
        float[] kp = tombKeep;
        if (!suit && useTable && tombTable != null && plain != null && tombProf[sex] != null && kp != null) {
            Object k = keepFor(player, data, sex, kp, path);
            if (k == KEEP_LATER) keepLater = true;
            else if (k instanceof KeepRoom.Keep) keep = (KeepRoom.Keep) k;
        }
        Map<String, float[]> byName = new HashMap<>();
        float[] own = path == null ? null : pieceCm.get(path);    // this piece's extra (right-click), or none
        float[] room = roomOf(allowCm, own);                      // the body's, plus that
        float[] gc = gearCm;
        boolean isGear = false;
        if (bodySuit(path)) {
            room = own;                                           // a body worn as clothes (fur): the skin, only its extra
        } else if (path != null && gc != null && gear.contains(path)) {
            room = roomOf(gc, own);                               // gear: what the clothes under it reach, plus its extra
            isGear = true;
        } else if (path != null && over.contains(path) && Allowance.any(overCm) && bottomMoved(sex)) {   // a top over a moved bottom
            room = room.clone();
            for (int i = 0; i < room.length && i < overCm.length; i++) room[i] += overCm[i];
        } else if (madeForBody(path, sex)) {
            room = own;                                           // made for this body: as it is, plus only its extra
        }
        // a rigid piece (a canteen): its middle moves out, the piece is not stretched (only for a mesh in the game's own
        // frame - another mod's in a space of its own would get the move of the wrong point)
        float[] mid = null, whole = null;
        float[] anc = path == null ? null : anchors.get(path);
        // (2026-12-06, Tomb's body) how far this piece sits off the skin per bone (cm, NaN unknown): a negative room
        // pulls it in at most to FLOOR_MARGIN off the skin, and gear goes out to clear the other mods' pieces under it
        KeepRoom.Profile[] prof = tombTable != null ? tombProf[sex] : null;
        float[] gapOwn = keep != null ? keep.loose : prof != null && path != null ? ownGap(path, sex) : null;
        float[] extra = isGear && prof != null && gapOwn != null ? gearPush(path, sex, gapOwn) : null;
        float[] floor = floors(gapOwn);
        if (room != null && (floor != null || extra != null) && path != null) logRoomLimits(path, sex, room, floor, extra);
        if (room != null && anc != null && Allowance.any(roomAt(room, gc, own, at(extra, (int) anc[3]), at(floor, (int) anc[3])))) {
            int ab = (int) anc[3];
            whole = Allowance.moveAt(sex, ab, roomAt(room, gc, own, at(extra, ab), at(floor, ab)), new float[]{ anc[0], anc[1], anc[2] });
            if (whole == null) room = null;                       // nothing moves that point: as it is
        } else if (room != null && rigid(path) && (Allowance.any(room) || extra != null)) {
            float[] bx = MeshInfo.box(player, data);
            String file = modelFile(path);
            if (bx != null && (file == null || file.toLowerCase(Locale.ROOT).endsWith(".x")))
                mid = new float[]{ (bx[0] + bx[3]) / 2, (bx[1] + bx[4]) / 2, (bx[2] + bx[5]) / 2 };
        }
        for (int b = 0; b < FitTable.BONES.length; b++) {
            float[] a = IDENTITY.clone();
            boolean any = false;
            if (suit) {
                any = suitMap(a, table, suitRows, p, b, sex, keyNames);
            } else if (useTable) {
                for (int k = 0; k < p.length && k < table.length; k++) {
                    if (p[k] == 0f || table[k] == null || b >= table[k].length || table[k][b] == null) continue;
                    float[] d = table[k][b];
                    for (int j = 0; j < 12; j++) a[j] += f * p[k] * d[j];
                    any = true;
                }
                if (hdOn && tombTable == null && addHD(a, sex, b, p)) any = true;
                if (any && keep != null && keep.p[b] != null) a = keepRoom(a, keep, b, table, plain, p, f, kp);
            }
            // the room in clothes, on top, whole (a belt over trousers moves out with them, tight or not)
            if (whole != null) {                                  // a rigid piece: the same move for every bone
                a[3] += whole[0];
                a[7] += whole[1];
                a[11] += whole[2];
                any = true;
            } else if (room != null) {
                float[] rb = roomAt(room, gc, own, at(extra, b), at(floor, b));
                if (mid != null ? Allowance.addAt(a, sex, b, rb, mid) : Allowance.add(a, sex, b, rb)) any = true;
            }
            if (any && changes(a)) byName.put(FitTable.BONES[b], a);
        }
        if (hung && !byName.isEmpty()) {
            float[] bx = MeshInfo.box(player, data), sp = bx == null ? null : MeshSpace.spaceKnown(player, data);
            if (bx != null && sp == null) return null;           // its space not told yet: asked again next time
            if (bx != null) moveWhole(byName, hungPoint(bx, sp));
        }
        // another mod's piece on Tomb's body (its points known): how far it reaches off the skin now, for the gear over it
        if (keep != null && !isGear && path != null && prof != null) storeReach(path, sex, data, byName, table, plain, p);
        for (int i = 0; i + 1 < FitTable.ALIAS.length; i += 2) {
            float[] src = byName.get(FitTable.ALIAS[i + 1]);
            if (src != null) byName.put(FitTable.ALIAS[i], src);
        }
        float[][] m = null;
        Map<String, Integer> names = (Map<String, Integer>) fBoneIndices.get(data);
        if (!byName.isEmpty() && names != null) {
            int max = -1;
            for (Integer idx : names.values()) if (idx != null) max = Math.max(max, idx);
            m = new float[max + 1][];
            boolean any = false;
            for (Map.Entry<String, Integer> e : names.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue() < 0) continue;
                float[] a = byName.get(e.getKey());
                if (a != null) {
                    m[e.getValue()] = a;
                    any = true;
                }
            }
            if (!any) m = null;
        }
        if (m != null) {
            // other mods' meshes in a space of their own (FBX x100...), and the guards (an odd rig, a piece far off the body)
            m = MeshSpace.convert(player, data, m, "rough fit: " + MeshInfo.path(player, data), MeshInfo.box(player, data));
            if (m == null) return null;                          // not yet: try again next time
            if (m.length == 0) m = null;
        }
        // the model's name (or, on Tomb's body, its space) not found yet: asked again in a second (not every frame,
        // should it never be found)
        mapsCache.put(data, new Object[]{ key, m, path != null && !keepLater ? Long.MAX_VALUE : System.nanoTime() + 1_000_000_000L,
                isGear && prof != null ? (Object) genUsed : null });
        return m;
    }

    private static float at(float[] a, int i) {
        return a == null || i < 0 || i >= a.length ? Float.NaN : a[i];
    }

    /** per bone: the floor of the room (cm <= 0) from how far the piece sits off the skin there, or null */
    private static float[] floors(float[] gapOwn) {
        if (gapOwn == null) return null;
        float[] f = new float[gapOwn.length];
        boolean any = false;
        for (int b = 0; b < f.length; b++) {
            f[b] = Float.isNaN(gapOwn[b]) ? Float.NaN : -Math.max(0f, gapOwn[b] - FLOOR_MARGIN);
            if (!Float.isNaN(f[b])) any = true;
        }
        return any ? f : null;
    }

    /**
     * How far a piece the patch has no points of sits off the skin, per bone (cm, NaN unknown): the mod's measure
     * (gearown=, by region: a bone takes the closest of the regions its room moves), or null.
     */
    private static float[] ownGap(String path, int sex) {
        float[] go = gearOwn.get(path);
        if (go == null) return null;
        float[] g = new float[FitTable.BONES.length];
        boolean any = false;
        for (int b = 0; b < g.length; b++) {
            g[b] = Float.NaN;
            for (int r = 0; r < go.length && r < Allowance.REGIONS.length; r++) {
                if (Float.isNaN(go[r]) || !Allowance.touches(sex, r, b)) continue;
                g[b] = Float.isNaN(g[b]) ? go[r] : Math.min(g[b], go[r]);
            }
            if (!Float.isNaN(g[b])) any = true;
        }
        return any ? g : null;
    }

    /**
     * The gear's push per bone (cm, NaN none): the furthest the pieces under it reach off the skin now (reachOf, this
     * shape and sex), plus GEAR_MARGIN, less how far the gear sits off the skin itself. null: nothing to clear.
     */
    private static float[] gearPush(String path, int sex, float[] gapOwn) {
        int stamp = version * 2 + sex;
        float[] e = null;
        for (String u : gearUnder) {
            if (u.equals(path)) continue;
            Object[] r = reachOf.get(u);
            if (r == null || (Integer) r[0] != stamp) continue;
            float[] reach = (float[]) r[1];
            for (int b = 0; b < reach.length && b < gapOwn.length; b++) {
                if (Float.isNaN(reach[b]) || Float.isNaN(gapOwn[b])) continue;
                float push = reach[b] + GEAR_MARGIN - gapOwn[b];
                if (push <= 0f) continue;
                if (e == null) {
                    e = new float[FitTable.BONES.length];
                    java.util.Arrays.fill(e, Float.NaN);
                }
                e[b] = Float.isNaN(e[b]) ? push : Math.max(e[b], push);
            }
        }
        return e;
    }

    /** keeps how far this piece (another mod's, its points known) reaches off the skin with its maps now */
    private static void storeReach(String path, int sex, Object data, Map<String, float[]> byName, float[][][] table,
                                   float[][][] plain, float[] p) {
        Object[] src = keepSrc.get(data);
        if (src == null || tombProf[sex] == null) return;
        int nb = FitTable.BONES.length;
        float[][] maps = new float[nb][], skin = new float[nb][];
        for (int b = 0; b < nb; b++) {
            maps[b] = byName.get(FitTable.BONES[b]);
            // the skin's own growth: the plain rows (the table's where a key has none), as keepRoom's
            float[] a2 = IDENTITY.clone();
            for (int k = 0; k < p.length && k < table.length; k++) {
                if (p[k] == 0f || table[k] == null || b >= table[k].length || table[k][b] == null) continue;
                float[] d = plain != null && k < plain.length && plain[k] != null && b < plain[k].length && plain[k][b] != null ? plain[k][b] : table[k][b];
                for (int j = 0; j < 12; j++) a2[j] += p[k] * d[j];
            }
            skin[b] = a2;
        }
        float[] sp = (float[]) src[1];
        float[] reach = KeepRoom.reach((KeepRoom.Cloud) src[0], sp.length == 0 ? null : sp, tombProf[sex], maps, skin, 0.75);
        for (float v : reach) if (Float.isInfinite(v)) return;       // (NaN: too few points there - kept as unknown)
        int stamp = version * 2 + sex;
        Object[] old = reachOf.get(path);
        boolean same = old != null && (Integer) old[0] == stamp && java.util.Arrays.equals((float[]) old[1], reach);
        reachOf.put(path, new Object[]{ stamp, reach });
        if (!same) {
            reachGen++;
            if (gearLogs++ < 20 && gearUnder.contains(path)) {
                StringBuilder sb = new StringBuilder();
                for (int b = 0; b < nb; b++) {
                    if (Float.isNaN(reach[b])) continue;
                    sb.append(sb.length() == 0 ? "" : ", ").append(FitTable.BONES[b].replace("Bip01_", ""))
                            .append(String.format(Locale.ROOT, " %.1f", reach[b]));
                }
                RBSHook.log("rough fit: " + path + " reaches off the skin now (cm, the furthest quarter): " + sb + " - the gear over it clears that");
            }
        }
    }

    /** a line when a negative room is held at the skin, or the gear goes out over the pieces under it (a few each) */
    private static void logRoomLimits(String path, int sex, float[] room, float[] floor, float[] extra) {
        StringBuilder held = new StringBuilder(), pushed = new StringBuilder();
        for (int b = 0; b < FitTable.BONES.length; b++) {
            String bn = FitTable.BONES[b].replace("Bip01_", "");
            float fl = at(floor, b);
            if (!Float.isNaN(fl)) {
                float lowest = 0f;
                for (int r = 0; r < room.length; r++) if (Allowance.touches(sex, r, b)) lowest = Math.min(lowest, room[r]);
                if (lowest < fl) held.append(held.length() == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%s %.1f -> %.1f", bn, lowest, fl));
            }
            float ex = at(extra, b);
            if (!Float.isNaN(ex)) pushed.append(pushed.length() == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%s %.1f", bn, ex));
        }
        if (held.length() > 0 && floorLogs++ < 20)
            RBSHook.log("room in clothes: " + path + " is pulled in only as far as it sits off the skin (cm, bone: asked -> held at): " + held);
        if (pushed.length() > 0 && gearLogs++ < 20)
            RBSHook.log("room in clothes: the gear " + path + " goes out over the other mods' clothes under it (cm, at least): " + pushed);
    }

    /**
     * Tomb's body: this bone's map so the piece keeps its own room (KeepRoom). The table's map a and the plain rows' map
     * mixed by how far the piece's closest quarter sits off the skin there (lo .. hi cm: from all table to all plain),
     * then I + (map - I) P: the bone's map taken at most g beyond the skin under each of the piece's points.
     */
    private static float[] keepRoom(float[] a, KeepRoom.Keep keep, int b, float[][][] table, float[][][] plain, float[] p, float f, float[] kp) {
        float share = KeepRoom.plainShare(keep.loose[b], kp);
        float[] a2 = null;
        if (share > 0f) {
            a2 = IDENTITY.clone();
            for (int k = 0; k < p.length && k < table.length; k++) {
                if (p[k] == 0f || table[k] == null || b >= table[k].length || table[k][b] == null) continue;
                float[] d = k < plain.length && plain[k] != null && b < plain[k].length && plain[k][b] != null ? plain[k][b] : table[k][b];
                for (int j = 0; j < 12; j++) a2[j] += f * p[k] * d[j];
            }
        }
        float[] out = KeepRoom.mix(a, a2, share, keep.p[b]);
        return MeshSpace.finite(out) ? out : a;
    }

    /** this piece's KeepRoom.Keep (worked out once per piece and table), NO_KEEP (grows as before) or KEEP_LATER */
    private static Object keepFor(Object player, Object data, int sex, float[] kp, String path) throws Exception {
        int key = keepVersion * 2 + sex;
        Object[] c = keepCache.get(data);
        if (c != null && (Integer) c[0] == key) return c[1];
        Object mesh = MeshInfo.mesh(player, data);
        if (mesh == null) return KEEP_LATER;                      // not found among the character's models yet
        KeepRoom.Cloud cl = KeepRoom.cloud(mesh);
        Object r;
        if (cl == null || cl.n < 8) {
            r = NO_KEEP;
            if (keepLogs++ < 20) RBSHook.log("rough fit: " + path + ": its points were not read as it loaded - on Tomb's body it grows as before");
        } else {
            float[] sp = MeshSpace.spaceKnown(player, data);
            if (sp == null) return KEEP_LATER;                    // its space not told yet
            KeepRoom.Keep k = KeepRoom.analyse(cl, sp.length == 0 ? null : sp, tombProf[sex], kp[0] / 100f);
            r = k;
            keepSrc.put(data, new Object[]{ cl, sp });           // (its reach for the gear over it: storeReach)
            if (keepLogs++ < 40) {
                StringBuilder sb = new StringBuilder();
                for (int b = 0; b < FitTable.BONES.length; b++) {
                    if (k.p[b] == null || Float.isNaN(k.loose[b]) || k.loose[b] < kp[1]) continue;
                    sb.append(sb.length() == 0 ? "" : ", ").append(FitTable.BONES[b].replace("Bip01_", ""))
                            .append(String.format(Locale.ROOT, " %.1f", k.loose[b]));
                }
                RBSHook.log("rough fit: " + path + " keeps its own room on Tomb's body (" + k.points + " points"
                        + (sb.length() == 0 ? ", close to the skin everywhere" : "; loose, cm off the skin: " + sb) + ")");
            }
        }
        keepCache.put(data, new Object[]{ key, r });
        return r;
    }

    /**
     * Small pieces worn tight on the body, by the model's file name: belts, chokers and necklaces, holsters, fanny
     * packs and pouches, straps, harnesses, webbing, bandoliers, suspenders, garters, bracelets. The tables' room
     * (boost 1.2, for clothes over the skin) put them too far out: another mod's belt (Frockin Splendor Vol.6
     * Belt_Deco_F) sat 1.9 cm off the waist at 85 kg where it was made 0.8 cm off - "a purple belt looks a bit thick"
     * (user, 2026-11-19; Silver Chariot's bags and holsters floated, another mod's). x0.8: 1.2 cm at 85 kg, 1.1 at 110
     * (was 2.05), no skin out up to 110 kg, at 130 kg no worse than before (scratchpad belt_scale.py). The HD body's
     * extra room stays whole (its skin is rounder).
     */
    static final float TIGHT = 0.8f;
    static final String[] TIGHT_WORDS = { "belt", "choker", "necklace", "pendant", "holster", "fanny", "pouch", "strap",
            "harness", "webbing", "bandolier", "suspender", "garter", "bracelet" };
    /** names with those words that are not small tight pieces (a belted coat, a strapless dress) */
    static final String[] NOT_TIGHT = { "belted", "strapless" };

    /** one rigid= line (model|x,y,z|bone name) into an; a line that does not read is left out */
    private static void rigidRow(String v, Map<String, float[]> an) {
        try {
            String[] f = v.split("\\|");
            if (f.length < 3) return;
            String[] c = f[1].split(",");
            int bone = indexOf(FitTable.BONES, f[2].trim());
            if (c.length < 3 || bone < 0) return;
            an.put(MeshInfo.norm(f[0].trim()), new float[]{ Float.parseFloat(c[0].trim()), Float.parseFloat(c[1].trim()),
                    Float.parseFloat(c[2].trim()), bone });
        } catch (NumberFormatException ignored) {}
    }

    /** rigid pieces that the room in clothes moves whole (as export_datasets' RIGID_ITEMS: the canteen) */
    static final String[] RIGID_WORDS = { "canteen", "flask", "thermos", "bottle" };

    static boolean rigid(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(Locale.ROOT);
        int s = n.lastIndexOf('/');
        if (s >= 0) n = n.substring(s + 1);
        for (String w : RIGID_WORDS) if (n.contains(w)) return true;
        return false;
    }

    /**
     * One hard thing hung beside the body: a helmet on the belt (user, 2026-12-20, Brita's armour: "หมวกห้อยเข็มขัดไม่ให้
     * ยืด"). It hangs on one bone, so that bone's map drew it out to an egg (x1.7 front to back at 130 kg). It keeps its
     * size and goes where the body pushes the side of it towards the body.
     */
    static boolean hung(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        return n.contains("helmet") && n.contains("belt") && !n.contains("belted");
    }

    /** the middle of the piece, a quarter of its size towards the body's axis (the game's space); box in the mesh's own
     *  space, sp: that space to the game's (MeshSpace.spaceKnown, empty: it is the game's) */
    static float[] hungPoint(float[] box, float[] sp) {
        float[] lo = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE }, hi = { -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
        for (int k = 0; k < 8; k++) {
            float x = box[(k & 1) == 0 ? 0 : 3], y = box[(k & 2) == 0 ? 1 : 4], z = box[(k & 4) == 0 ? 2 : 5];
            for (int a = 0; a < 3; a++) {
                float v = sp.length < 12 ? (a == 0 ? x : a == 1 ? y : z) : sp[a * 4] * x + sp[a * 4 + 1] * y + sp[a * 4 + 2] * z + sp[a * 4 + 3];
                lo[a] = Math.min(lo[a], v);
                hi[a] = Math.max(hi[a], v);
            }
        }
        float[] axis = { 0f, 0f, 0.02f }, c = new float[3];
        for (int a = 0; a < 3; a++) {
            float mid = (lo[a] + hi[a]) / 2, q = a == 1 ? 0f : (hi[a] - lo[a]) / 4;
            c[a] = Math.max(mid - q, Math.min(mid + q, axis[a]));
        }
        return c;
    }

    /** every bone's map becomes the pelvis map's move of the point c: no turn, no stretch */
    static void moveWhole(Map<String, float[]> byName, float[] c) {
        float[] a = byName.get("Bip01_Pelvis");
        byName.clear();
        if (a == null) return;
        float[] m = IDENTITY.clone();
        for (int r = 0; r < 3; r++) m[r * 4 + 3] = a[r * 4] * c[0] + a[r * 4 + 1] * c[1] + a[r * 4 + 2] * c[2] + a[r * 4 + 3] - c[r];
        if (!MeshSpace.finite(m)) return;
        for (String b : FitTable.BONES) byName.put(b, m);
    }

    static boolean tight(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        int s = n.lastIndexOf('/');
        if (s >= 0) n = n.substring(s + 1);
        for (String w : NOT_TIGHT) if (n.contains(w)) return false;
        for (String w : TIGHT_WORDS) if (n.contains(w)) return true;
        return false;
    }

    /**
     * The HD body stands out of the low-poly one the tables above fit to (facets rounded out, round legs, a heavy
     * woman's inner thighs filled): its extra maps, base once, a shape parameter by its value, fill by the fill gain of
     * the amount. True when anything was added to a.
     */
    private static boolean addHD(float[] a, int sex, int bone, float[] p) {
        float[][][] table = PlayerFitTableHD.DELTA[sex];
        float amount = p[0] - p[1];                               // PlayerFitTable.KEYS: fat, thin, ...
        boolean any = false;
        for (int k = 0; k < PlayerFitTableHD.KEYS.length && k < table.length; k++) {
            String key = PlayerFitTableHD.KEYS[k];
            float c;
            if (key.equals("base")) c = 1f;
            else if (key.equals("fill")) c = fillGain(amount);
            else {
                int i = indexOf(PlayerFitTable.KEYS, key);
                c = i < 0 || i >= p.length ? 0f : p[i];
            }
            if (c == 0f || table[k] == null || bone >= table[k].length || table[k][bone] == null) continue;
            float[] d = table[k][bone];
            for (int j = 0; j < 12; j++) a[j] += c * d[j];
            any = true;
        }
        return any;
    }

    /**
     * The water body (the mod's stamp says water=1, 2026-11-24): its weight knots (w1..) and its belly after eating
     * (m1.., times the meal) instead of fat / thin / belly - the shares of the two knots round the amount, as
     * RealBodyShape.knotShares does (the knots leave out amount 0: none there; below the lowest the move goes on in
     * line through 0, above the highest it stays).
     */
    static void water(float[] p, float amount, float meal, int sex) {
        for (int i = 0; i < p.length; i++) {
            String key = PlayerFitTable.KEYS[i];
            if (key.equals("fat") || key.equals("thin") || key.equals("belly")) p[i] = 0f;
        }
        int s = Math.max(0, Math.min(sex, PlayerFitTable.KNOTS.length - 1));
        float[] knots = PlayerFitTable.KNOTS.length > 0 ? PlayerFitTable.KNOTS[s] : new float[0];
        float[] meals = PlayerFitTable.MEALS.length > 0 ? PlayerFitTable.MEALS[Math.min(s, PlayerFitTable.MEALS.length - 1)] : new float[0];
        float zeroAt = PlayerFitTable.ZERO.length > s ? PlayerFitTable.ZERO[s] : 0f;
        put(p, "w", knotShares(knots, amount, true, zeroAt), 1f);
        if (meal != 0f) put(p, "m", knotShares(meals, amount, false, 0f), meal);
    }

    private static void put(float[] p, String pre, float[] shares, float scale) {
        for (int k = 0; k < shares.length; k++) {
            if (shares[k] == 0f) continue;
            int i = indexOf(PlayerFitTable.KEYS, pre + (k + 1));
            if (i >= 0 && i < p.length) p[i] += shares[k] * scale;
        }
    }

    /**
     * share of each knot (index k = array k + 1) for an amount; zero: the point at amount zeroAt (the game's model, no
     * array: 0 = 68 kg, below for a 55 kg female model) is between
     */
    static float[] knotShares(float[] knots, float a, boolean zero, float zeroAt) {
        int n = knots.length;
        float[] out = new float[n];
        if (n == 0) return out;
        float[] xs = new float[n + (zero ? 1 : 0)];
        int[] id = new int[xs.length];
        for (int i = 0; i < n; i++) { xs[i] = knots[i]; id[i] = i; }
        if (zero) { xs[n] = zeroAt; id[n] = -1; }
        for (int i = 1; i < xs.length; i++) {                   // sort by amount (few points)
            for (int j = i; j > 0 && xs[j - 1] > xs[j]; j--) {
                float t = xs[j]; xs[j] = xs[j - 1]; xs[j - 1] = t;
                int u = id[j]; id[j] = id[j - 1]; id[j - 1] = u;
            }
        }
        int last = xs.length - 1;
        if (a <= xs[0]) {
            if (id[0] >= 0) out[id[0]] = (zero && xs[0] < zeroAt) ? (a - zeroAt) / (xs[0] - zeroAt) : 1f;
        } else if (a >= xs[last]) {
            if (id[last] >= 0) out[id[last]] = 1f;
        } else {
            for (int i = 0; i < last; i++) {
                if (a <= xs[i + 1]) {
                    float t = (a - xs[i]) / (xs[i + 1] - xs[i]);
                    if (id[i] >= 0) out[id[i]] += 1f - t;
                    if (id[i + 1] >= 0) out[id[i + 1]] += t;
                    break;
                }
            }
        }
        return out;
    }

    /** the HD add-on's inner thigh fill: none below the first amount, all from the last, straight lines between */
    static float fillGain(float amount) {
        return gain(PlayerFitTableHD.FILL_GAIN, amount);
    }

    /** a gain by the amount from pairs amount, gain, ... (straight lines between, flat outside); 0 without pairs */
    static float gain(float[] g, float amount) {
        if (g == null || g.length < 2) return 0f;
        if (amount <= g[0]) return g[1];
        for (int i = 2; i + 1 < g.length; i += 2) {
            if (amount <= g[i]) return g[i - 1] + (g[i + 1] - g[i - 1]) * (amount - g[i - 2]) / (g[i] - g[i - 2]);
        }
        return g[g.length - 1];
    }

    private static String[] tombKeys() {
        String[] k = java.util.Arrays.copyOf(PlayerFitTable.KEYS, PlayerFitTable.KEYS.length + 1);
        k[k.length - 1] = "fill";
        return k;
    }

    /** one tomb= row of the fit file into t[sex][key][bone]; false when it does not read */
    private static boolean tombRow(String v, float[][][][] t) {
        String[] f = v.trim().split("\\s+");
        if (f.length != 15) return false;
        int sex = f[0].equals("Female") ? 0 : f[0].equals("Male") ? 1 : -1;
        int key = indexOf(TOMB_KEYS, f[1]), bone = indexOf(FitTable.BONES, f[2]);
        if (sex < 0 || key < 0 || bone < 0) return false;
        float[] d = new float[12];
        try {
            for (int j = 0; j < 12; j++) d[j] = Float.parseFloat(f[3 + j]);
        } catch (NumberFormatException e) {
            return false;
        }
        for (float x : d) if (Float.isNaN(x) || Float.isInfinite(x) || Math.abs(x) > 1000f) return false;
        if (t[sex] == null) t[sex] = new float[TOMB_KEYS.length][FitTable.BONES.length][];
        t[sex][key][bone] = d;
        return true;
    }

    /** tombkeep=g,lo,hi (cm): g 0 .. 10, 0 <= lo < hi <= 20; null when it does not read */
    static float[] keepValues(String v) {
        String[] f = v.split(",");
        if (f.length != 3) return null;
        float[] k = new float[3];
        try {
            for (int i = 0; i < 3; i++) k[i] = Float.parseFloat(f[i].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        for (float x : k) if (!Float.isFinite(x)) return null;
        return k[0] >= 0f && k[0] <= 10f && k[1] >= 0f && k[1] < k[2] && k[2] <= 20f ? k : null;
    }

    private static float[] gainPairs(String v) {
        String[] f = v.split(",");
        if (f.length < 2 || f.length % 2 != 0) return null;
        float[] g = new float[f.length];
        try {
            for (int i = 0; i < f.length; i++) g[i] = Float.parseFloat(f[i].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        for (int i = 2; i < g.length; i += 2) if (!(g[i] > g[i - 2])) return null;     // amounts must rise
        return g;
    }

    /** allow=belly,waist,hips,butt,thighs,calves (cm, 0 .. 5 each; a bad number counts as 0) */
    /** one piece= row (model|cm,cm,... in Allowance.REGIONS order) into m; a row that does not read is left out */
    static boolean pieceRow(String v, Map<String, float[]> m) {
        int bar = v.lastIndexOf('|');
        if (bar <= 0 || bar >= v.length() - 1) return false;
        String path = MeshInfo.norm(v.substring(0, bar).trim());
        if (path.isEmpty()) return false;
        m.put(path, pieceValues(v.substring(bar + 1)));
        return true;
    }

    /** a piece's extra: cm, -3 .. +5 (user, 2026-11-21: "ปรับได้ -2 ถึง +5" - less room for a piece too big as well;
     *  2026-11-22 "รายชิ้นเป็น -3 +5"). The body's own room (allow=) stays 0 .. 5: below 0 every piece would tighten */
    static float[] pieceValues(String v) { return rangeValues(v, -3f, 5f); }

    private static float[] allowValues(String v) { return rangeValues(v, 0f, 5f); }

    /** the gear's room (gearroom=): the most of the pieces under it - the body's + a piece's own + the tops' extra */
    static float[] gearValues(String v) { return rangeValues(v, 0f, 15f); }

    /** one gearown= row (model|cm,... in Allowance.REGIONS order, negative: unknown -> NaN) into m */
    static boolean gearOwnRow(String v, Map<String, float[]> m) {
        int bar = v.lastIndexOf('|');
        if (bar <= 0 || bar >= v.length() - 1) return false;
        String path = MeshInfo.norm(v.substring(0, bar).trim());
        if (path.isEmpty()) return false;
        float[] out = new float[Allowance.REGIONS.length];
        java.util.Arrays.fill(out, Float.NaN);
        String[] parts = v.substring(bar + 1).split(",");
        boolean any = false;
        for (int i = 0; i < parts.length && i < out.length; i++) {
            try {
                float x = Float.parseFloat(parts[i].trim());
                if (Float.isFinite(x) && x >= 0f) {
                    out[i] = Math.min(x, 30f);
                    any = true;
                }
            } catch (NumberFormatException ignored) {
                // unknown
            }
        }
        if (any) m.put(path, out);
        return any;
    }

    /**
     * The room this bone's map takes (cm by Allowance.REGIONS): room as worked out for the piece, the gear's push to
     * clear what it sits on (extra cm, NaN none: then max(gearroom, extra) + its own extra in place of gearroom + own),
     * and the floor (floor cm <= 0, NaN none: no part pulls the piece in further). The same array when nothing changes.
     */
    static float[] roomAt(float[] room, float[] gc, float[] own, float extra, float floor) {
        if (room == null) return null;
        float[] r = room;
        if (!Float.isNaN(extra) && extra > 0f && gc != null) {
            r = new float[room.length];
            for (int i = 0; i < r.length; i++) {
                r[i] = Math.max(i < gc.length ? gc[i] : 0f, extra) + (own != null && i < own.length ? own[i] : 0f);
            }
        }
        if (!Float.isNaN(floor)) {
            for (int i = 0; i < r.length; i++) {
                if (r[i] < floor) {
                    if (r == room) r = room.clone();
                    r[i] = floor;
                }
            }
        }
        return r;
    }

    private static float[] rangeValues(String v, float lo, float hi) {
        float[] out = new float[Allowance.REGIONS.length];
        String[] parts = v.split(",");
        for (int i = 0; i < parts.length && i < out.length; i++) {
            try {
                float x = Float.parseFloat(parts[i].trim());
                out[i] = Float.isFinite(x) ? Math.max(lo, Math.min(hi, x)) : 0f;
            } catch (NumberFormatException ignored) {
                out[i] = 0f;
            }
        }
        return out;
    }

    private static int indexOf(String[] keys, String key) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(key)) return i;
        return -1;
    }

    /** not the identity (a change of at least 0.1 mm / 0.1 %) */
    private static boolean changes(float[] a) {
        for (int j = 0; j < 12; j++) if (Math.abs(a[j] - IDENTITY[j]) > 1e-4f) return true;
        return false;
    }

    // ---------------- files ----------------

    private static synchronized void load() {
        long now = System.nanoTime();
        if (now < nextCheck) return;
        // two file dates twice a second: other mods' clothes follow a new body within 0.5 s (2 s before; the
        // test weight key, Ctrl+Shift+F7, rebuilds and reloads the body at once - 2026-11-18)
        nextCheck = now + 500_000_000L;
        try {
            // (each where the Lua wrote it last: ~/Zomboid/Lua, or the game 42.23's mod storage - ModFiles)
            Path cfg = ModFiles.luaFile(CONFIG), stamp = ModFiles.luaFile(STAMP);
            long cm = Files.exists(cfg) ? Files.getLastModifiedTime(cfg).toMillis() : 0;
            long sm = Files.exists(stamp) ? Files.getLastModifiedTime(stamp).toMillis() : 0;
            if (cm == cfgMtime && sm == stampMtime) return;
            boolean cfgChanged = cm != cfgMtime;
            cfgMtime = cm;
            stampMtime = sm;
            boolean wasOn = on;
            if (cfgChanged) {
                boolean r = false, f = true, h = false;
                Set<String> k = new HashSet<>(), sk = new HashSet<>();
                float[][][][] tt = new float[2][][][], tpl = new float[2][][][];
                KeepRoom.Profile[][] tpf = new KeepRoom.Profile[2][];
                float[] tg = null, tk = null;
                int kRows = 0, kBad = 0;
                boolean ml = true;
                float[] al = new float[Allowance.REGIONS.length], ao = new float[Allowance.REGIONS.length];
                Set<String> ov = new HashSet<>(), bo = new HashSet<>(), fi = new HashSet<>();
                Map<String, float[]> an = new HashMap<>(), pc = new HashMap<>();
                Set<String> ge = new HashSet<>(), gu = new HashSet<>();
                Map<String, float[]> go = new HashMap<>();
                float[] gr = null;
                float ar = 0f;
                int tRows = 0, tBad = 0;
                if (cm > 0 && cm + 5000 >= liveSince) {           // written in this session: the mod is on
                    for (String line : Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                        int eq = line.indexOf('=');
                        if (eq < 0 || line.trim().startsWith("#")) continue;
                        String key = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
                        if (key.equals("rough")) r = v.equals("1") || v.equalsIgnoreCase("true");
                        else if (key.equals("female")) f = !(v.equals("0") || v.equalsIgnoreCase("false"));
                        else if (key.equals("male")) ml = !(v.equals("0") || v.equalsIgnoreCase("false"));
                        else if (key.equals("hd")) h = v.equals("1") || v.equalsIgnoreCase("true");
                        else if (key.equals("known") && !v.isEmpty()) k.add(MeshInfo.norm(v));
                        else if (key.equals("skip") && !v.isEmpty()) sk.add(MeshInfo.norm(v));
                        else if (key.equals("tomb")) {
                            if (tombRow(v, tt)) tRows++;
                            else tBad++;
                        } else if (key.equals("tombgain")) tg = gainPairs(v);
                        else if (key.equals("tombplain")) {
                            if (tombRow(v, tpl)) kRows++;
                            else kBad++;
                        } else if (key.equals("tombprof")) {
                            if (KeepRoom.profRow(v, tpf)) kRows++;
                            else kBad++;
                        } else if (key.equals("tombkeep")) tk = keepValues(v);
                        else if (key.equals("allow")) al = allowValues(v);
                        else if (key.equals("allowover")) ao = allowValues(v);
                        else if (key.equals("over") && !v.isEmpty()) ov.add(MeshInfo.norm(v));
                        else if (key.equals("bottom") && !v.isEmpty()) bo.add(MeshInfo.norm(v));
                        else if (key.equals("fits") && !v.isEmpty()) fi.add(MeshInfo.norm(v));
                        else if (key.equals("rigid")) rigidRow(v, an);
                        else if (key.equals("piece")) pieceRow(v, pc);
                        else if (key.equals("gearroom")) gr = gearValues(v);
                        else if (key.equals("gear") && !v.isEmpty()) ge.add(MeshInfo.norm(v));
                        else if (key.equals("gearunder") && !v.isEmpty()) gu.add(MeshInfo.norm(v));
                        else if (key.equals("gearown")) gearOwnRow(v, go);
                        else if (key.equals("armroom")) {
                            try {
                                ar = Math.max(0f, Math.min(10f, Float.parseFloat(v)));
                            } catch (NumberFormatException ignored) {
                                // left at none
                            }
                        }
                    }
                }
                if (ar != armRoomCm) RBSHook.log(String.format(Locale.ROOT, "arm spread: the clothes under the arms take %.1f cm", ar));
                armRoomCm = ar;
                anchors = an;
                allowCm = al;
                overCm = ao;
                over = ov;
                bottoms = bo;
                fits = fi;
                pieceCm = pc;
                gear = ge;
                gearCm = gr;
                gearUnder = gu;
                gearOwn = go;
                if (gr != null && !ge.isEmpty()) {
                    StringBuilder sb = new StringBuilder("room in clothes, the gear on the clothes (the most of what it sits on):");
                    for (int i = 0; i < gr.length; i++) sb.append(String.format(Locale.ROOT, " %s %.1f cm", Allowance.REGIONS[i], gr[i]));
                    sb.append(" - ").append(ge);
                    if (!gu.isEmpty()) sb.append(", over ").append(gu);
                    if (!go.isEmpty()) sb.append(", measured gear: ").append(go.keySet());
                    RBSHook.log(sb.toString());
                }
                if (!pc.isEmpty()) {
                    StringBuilder sb = new StringBuilder("room in clothes, extra for single pieces, on top of the body's:");
                    for (Map.Entry<String, float[]> e : pc.entrySet()) {
                        sb.append(' ').append(e.getKey()).append(" (");
                        float[] c = e.getValue();
                        for (int i = 0; i < c.length; i++) sb.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT, "%.1f", c[i]));
                        sb.append(" cm)");
                    }
                    RBSHook.log(sb.toString());
                }
                if (Allowance.any(al)) {
                    StringBuilder sb = new StringBuilder("room in clothes:");
                    for (int i = 0; i < al.length; i++) sb.append(String.format(Locale.ROOT, " %s %.1f cm", Allowance.REGIONS[i], al[i]));
                    if (!ov.isEmpty() && Allowance.any(ao)) sb.append(", tops over the trousers / skirt get its room too: ").append(ov)
                            .append(" (bottoms ").append(bo).append(")");
                    if (!fi.isEmpty()) sb.append(", ").append(fi.size()).append(" model(s) made for the body worn keep their fit");
                    RBSHook.log(sb.toString());
                }
                known = k;
                skip = sk;
                femaleOn = f;
                maleOn = ml;
                hdOn = h;
                tomb = tt;
                tombGain = tg;
                boolean keepOk = tk != null && (tt[0] != null && tpl[0] != null && tpf[0] != null || tt[1] != null && tpl[1] != null && tpf[1] != null);
                tombPlain = tpl;
                tombProf = tpf;
                tombKeep = keepOk ? tk : null;
                keepVersion++;
                on = r;
                pieces.clear();
                if (on) RBSHook.log("rough fit: on - " + k.size() + " model(s) have the mod's own data, other 3D clothes on the player are fitted roughly"
                        + (f && ml ? "" : f ? " (women only: men keep another mod's body)" : ml ? " (men only: women keep another mod's body)"
                            : " (nobody now: another mod's body for both)") + (sk.isEmpty() ? "" : ", skip list: " + sk)
                        + (h ? ", HD body: a little more room for its rounder skin" : "")
                        + (tRows > 0 ? ", Tomb's body: its own table (" + (tt[0] != null ? "women" : "") + (tt[0] != null && tt[1] != null ? " and " : "")
                            + (tt[1] != null ? "men" : "") + ", " + tRows + " rows" + (tg != null ? ", fill by the amount" : "") + ")" : "")
                        + (tBad > 0 ? " - " + tBad + " Tomb table row(s) did not read and were left out" : "")
                        + (keepOk ? String.format(Locale.ROOT, ", a piece keeps its own room there (grows at most %.1f cm beyond the skin; %.1f - %.1f cm off it: the skin's growth only; %d rows)", tk[0], tk[1], tk[2], kRows) : "")
                        + (kBad > 0 ? " - " + kBad + " keep-room row(s) did not read and were left out" : ""));
                else if (wasOn || cm > 0) RBSHook.log("rough fit: off" + (cm > 0 && cm + 5000 < liveSince ? " (the mod did not start this session)" : ""));
            }
            float[] p = new float[PlayerFitTable.KEYS.length];
            if (sm > 0) {
                Map<String, Float> v = new HashMap<>();
                for (String line : Files.readAllLines(stamp, StandardCharsets.UTF_8)) {
                    int eq = line.indexOf('=');
                    if (eq < 0) continue;
                    try {
                        v.put(line.substring(0, eq).trim(), Float.parseFloat(line.substring(eq + 1).trim()));
                    } catch (NumberFormatException ignored) {}
                }
                for (int i = 0; i < p.length; i++) {
                    String key = PlayerFitTable.KEYS[i];
                    float amount = v.getOrDefault("amount", 0f);
                    if (key.equals("fat")) p[i] = Math.max(amount, 0f);
                    else if (key.equals("thin")) p[i] = Math.max(-amount, 0f);
                    else p[i] = v.getOrDefault(key, 0f);
                }
                amount = v.getOrDefault("amount", 0f);
                // the knots by sex (a 55 kg female model has a 68 kg knot of its own, 2026-11-25); an older stamp: the first
                int sexRow = v.getOrDefault("female", 1f) > 0.5f ? 0 : 1;
                if (v.getOrDefault("water", 0f) > 0.5f) water(p, v.getOrDefault("amount", 0f), v.getOrDefault("meal", 0f), sexRow);
                if (on) RBSHook.log(String.format(Locale.ROOT, "rough fit: shape %.1f kg (amount %.4f, belly %.4f, chest %.4f, arms %.4f, legs %.4f, bust %.4f, hips %.4f, waist %.4f)",
                        v.getOrDefault("weight", 0f), v.getOrDefault("amount", 0f), p[2], p[3], p[4], p[5], p[6], p[7], p[8]));
            }
            params = p;
            version++;
        } catch (Throwable e) {
            RBSHook.warn("rough fit: could not read the mod's files: " + e);
        }
    }

    private static void summary() {
        fitted++;
        long now = System.nanoTime();
        if (now < summaryAt) return;
        summaryAt = now + 60_000_000_000L;
        RBSHook.log("rough fit: " + fitted + " clothing pose(s) fitted on players so far");
    }

    // ---------------- UI previews ----------------
    // The character info window draws the player with an AnimatedModel of its own: its AnimationPlayer has no
    // character, so without this the clothes fitted roughly in the world kept their own size there (user, 2026-11-14).
    // RBSHook.afterAnimatedPlayer tells which AnimatedModel an AnimationPlayer belongs to; only previews whose
    // character is a player are fitted (the corpse atlas's have none).

    /** AnimationPlayer -> the AnimatedModel it animates */
    private static final Map<Object, Object> previews = Collections.synchronizedMap(new WeakHashMap<>());
    private static Method amCharacter, amFemale;
    private static Field fAmInstance;

    static void rememberPreview(Object player, Object model) {
        if (player == null || model == null || failed) return;
        try {
            if (amCharacter == null) {
                Class<?> c = model.getClass();
                amCharacter = c.getMethod("getCharacter");
                amFemale = c.getMethod("isFemale");
                Field f = c.getDeclaredField("modelInstance");
                f.setAccessible(true);
                fAmInstance = f;
            }
            if (previews.get(player) != model) previews.put(player, model);
        } catch (Throwable e) {
            RBSHook.warn("rough fit: UI previews left as they are: " + e);
            amCharacter = null;
        }
    }

    /**
     * a preview showing the player: the character info window (its character a player, not an animal), or the
     * character creation screen - a new game or after a death, no character yet (dandark, 2026-11-21: Tomb's body
     * with the game's jeans shorts showed the thighs through them there, fine once in game). That one is told by
     * Hair.uiPreview (flat or animating, not a zombie); the corpse atlas and mannequins have no character either but
     * never animate and stay isometric: left alone. Its shape is the one the screen built (RealBodyShape_built.txt).
     */
    private static boolean previewOfPlayer(Object am) throws Exception {
        Object who = amCharacter.invoke(am);
        if (who == null) return Hair.uiPreview(am);
        return playerClass.isInstance(who) && !(Boolean) chrAnimal.invoke(who);
    }

    /** the AnimatedModel this AnimationPlayer animates, or null (for Hair: the previews of character creation...) */
    static Object previewModel(Object player) {
        return player == null ? null : previews.get(player);
    }

    /** the model instance of the player's UI preview this AnimationPlayer animates, or null (for MeshInfo) */
    static Object previewInstance(Object player) {
        Object am = player == null ? null : previews.get(player);
        if (am == null || fAmInstance == null) return null;
        try {
            return playerClass != null && previewOfPlayer(am) ? fAmInstance.get(am) : null;
        } catch (Throwable e) {
            return null;
        }
    }

    // ---------------- setup ----------------

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            if (!RBSHook.ensureInit()) throw new IllegalStateException("RBSHook not ready");
            ClassLoader cl = PlayerFit.class.getClassLoader();
            Class<?> ap = Class.forName("zombie.core.skinnedmodel.animation.AnimationPlayer", false, cl);
            Class<?> igc = Class.forName("zombie.characters.IsoGameCharacter", false, cl);
            Class<?> inst = Class.forName("zombie.core.skinnedmodel.model.ModelInstance", false, cl);
            Class<?> model = Class.forName("zombie.core.skinnedmodel.model.Model", false, cl);
            Class<?> mesh = Class.forName("zombie.core.skinnedmodel.model.ModelMesh", false, cl);
            Class<?> sd = Class.forName("zombie.core.skinnedmodel.model.SkinningData", false, cl);
            Class<?> mm = Class.forName("zombie.core.skinnedmodel.ModelManager", false, cl);
            playerClass = Class.forName("zombie.characters.IsoPlayer", false, cl);
            apCharacter = ap.getMethod("getIsoGameCharacter");
            chrFemale = igc.getMethod("isFemale");
            chrAnimal = igc.getMethod("isAnimal");
            chrGetModel = igc.getMethod("getModel");
            fInstModel = inst.getField("model");
            fModelMesh = model.getField("mesh");
            fMeshSkinning = mesh.getField("skinningData");
            fBoneIndices = sd.getField("boneIndices");
            modelManager = mm.getField("instance").get(null);
            fFemaleBody = mm.getField("femaleModel");
            fMaleBody = mm.getField("maleModel");
            try {
                Class<?> zfs = Class.forName("zombie.ZomboidFileSystem", false, cl);
                fileSystem = zfs.getField("instance").get(null);
                fsGetString = zfs.getMethod("getString", String.class);
            } catch (Throwable e) {
                RBSHook.warn("rough fit: cannot see which file the game loads for a model, the mod's own data is trusted: " + e);
            }
            long start = System.currentTimeMillis();
            try {
                start = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
            } catch (Throwable ignored) {}
            liveSince = start;
            ready = true;
            RBSHook.log("rough fit ready - the player's 3D clothes without the mod's data follow the body roughly");
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("rough fit init failed, clothes without data stay as they are: " + e);
        }
    }
}
