package rbs;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Body part masks for skins painted on another layout than the game's.
 * The game hides the skin under worn clothes by drawing it through the masks of the parts still seen
 * (media/textures/Body/Masks/&lt;Part&gt;.png, alpha): a texel inside no seen part's mask is not drawn. A body mod
 * whose skins (FemaleBody01..05 / MaleBody01..05) put something where the game's masks do not expect it - RealBodyShape_HD
 * bakes its faces into the lower corners, the game's Dress (skirt panel) mask and the empty texels above it - got
 * holes there: a skirt hid Dress, and anything worn at all left the texels outside every mask undrawn (user
 * 2026-11-30: holes in the face). Such a mod can ship the masks redrawn for its layout:
 * media/textures/RBSBodyMasks/Female|Male/&lt;Part&gt;.png, used in place of the game's file of the same name for its
 * skins only - the skin file and the masks must come from the same mod folder. No files -> nothing changes.
 * The game builds a dressed character's texture in two steps: the skin with blood and dirt (unmasked, its first layer
 * the skin file), then the model's own texture (ModelInstance.tex) drawing THAT result through the masks - so the
 * masked layers name no skin; the creator's model tells whose they are (2026-12-01: the first try looked for the skin
 * there and never swapped, the forehead still showed the road).
 *   ModelInstanceTextureCreator.init : the mod's masks are loaded, the texture waits for them; the creator is noted
 *   SmartTexture.calculate           : every layer of that creator's model texture drawn through one of the game's
 *                                      body masks gets the mod's one
 */
final class BodyMasks {
    static final String DIR = "media/textures/RBSBodyMasks/";
    private static final String[] PARTS = { "Head", "Torso", "Pelvis", "LeftArm", "LeftHand", "RightArm", "RightHand",
            "LeftLeg", "LeftFoot", "RightLeg", "RightFoot", "Dress", "Chest", "Waist", "Belt", "Crotch" };
    private static final Pattern SKIN = Pattern.compile("(?i)(?:^|[/\\\\])((Female|Male)Body0[1-5]a?)(?:\\.png)?$");
    private static final Pattern GAME_MASK = Pattern.compile("(?i)(?:^|/)(?:body/)?masks/([^/]+?)(?:\\.png)?$");

    private static volatile boolean failed, ready;
    private static Field fChrData, fBaseTexture, fNotReady, fCommands, fCmdTex, fCmdMask, fDataMi, fMiTex;
    private static Method getShared, texName, texReady, texFailure, fsGetString, mmFlags;
    private static Object fileSystem, modelManager;
    private static Class<?> charSmartClass;
    private static final Object MISSING = new Object();
    private static final Map<String, String> dirFor = new HashMap<>();      // skin file name -> masks folder, or ""
    private static final Map<String, Object> textures = new HashMap<>();    // mask path -> Texture, or MISSING
    /** texture creators of such skins -> the masks folder (a character's creator lives as long as its model) */
    private static final Map<Object, String> creators = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    /** mask Textures seen -> the game's part file name ("Head.png"), or "" for another mask */
    private static final Map<Object, String> gameMasks = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static int logged, swapLogs;

    private BodyMasks() {}

    private static boolean init(ClassLoader cl) {
        if (ready) return true;
        if (failed) return false;
        synchronized (BodyMasks.class) {
            if (ready) return true;
            try {
                Class<?> creator = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator", false, cl);
                Class<?> chrData = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator$CharacterData", false, cl);
                Class<?> tex = Class.forName("zombie.core.textures.Texture", false, cl);
                Class<?> smart = Class.forName("zombie.core.textures.SmartTexture", false, cl);
                Class<?> cmd = Class.forName("zombie.core.textures.TextureCombinerCommand", false, cl);
                Class<?> zfs = Class.forName("zombie.ZomboidFileSystem", false, cl);
                Class<?> mm = Class.forName("zombie.core.skinnedmodel.ModelManager", false, cl);
                charSmartClass = Class.forName("zombie.characterTextures.CharacterSmartTexture", false, cl);
                fChrData = creator.getDeclaredField("chrData");
                fChrData.setAccessible(true);
                fBaseTexture = chrData.getDeclaredField("baseTexture");
                fBaseTexture.setAccessible(true);
                fNotReady = creator.getDeclaredField("texturesNotReady");
                fNotReady.setAccessible(true);
                fDataMi = chrData.getDeclaredField("modelInstance");
                fDataMi.setAccessible(true);
                fMiTex = Class.forName("zombie.core.skinnedmodel.model.ModelInstance", false, cl).getField("tex");
                fCommands = smart.getField("commands");
                fCmdTex = cmd.getField("tex");
                fCmdMask = cmd.getField("mask");
                getShared = tex.getMethod("getSharedTexture", String.class, int.class);
                texName = tex.getMethod("getName");
                texReady = tex.getMethod("isReady");
                texFailure = tex.getMethod("isFailure");
                fileSystem = zfs.getField("instance").get(null);
                fsGetString = zfs.getMethod("getString", String.class);
                modelManager = mm.getField("instance").get(null);
                mmFlags = mm.getMethod("getTextureFlags");
                ready = true;
                return true;
            } catch (Throwable t) {
                failed = true;
                RBSHook.log("body masks: off, the game's classes are not as expected: " + t);
                return false;
            }
        }
    }

    /** the mod folder a file comes from ("c:/.../mods/x/42"), or null: not a file, or the game's own */
    private static String modRoot(String rel) {
        try {
            Object s = fsGetString.invoke(fileSystem, rel);
            if (!(s instanceof String) || !new File((String) s).isFile()) return null;
            String n = ((String) s).replace('\\', '/').toLowerCase(Locale.ROOT);
            int i = n.lastIndexOf("/media/");
            return i < 0 ? null : n.substring(0, i);
        } catch (Throwable t) {
            warn("file check failed: " + t);
            return null;
        }
    }

    /** the masks folder for a skin texture name (any of the game's spellings), or null */
    static String dirFor(String skinName) {
        if (skinName == null) return null;
        Matcher m = SKIN.matcher(skinName.trim());
        if (!m.find()) return null;
        String file = m.group(1), sex = m.group(2);
        String key = file.toLowerCase(Locale.ROOT);
        synchronized (dirFor) {
            String d = dirFor.get(key);
            if (d == null) {
                d = "";
                boolean female = sex.equalsIgnoreCase("female");
                String skin = "media/textures/Body/" + (female ? "Female" : "Male") + "Body"
                        + file.substring(sex.length() + 4).toLowerCase(Locale.ROOT) + ".png";    // "01" or "01a"
                String sub = DIR + (female ? "Female/" : "Male/");
                String skinRoot = modRoot(skin);
                if (skinRoot != null) {
                    for (String p : PARTS) {
                        String r = modRoot(sub + p + ".png");
                        if (r == null) continue;
                        if (r.equals(skinRoot)) d = sub;
                        else if (logged++ < 5) RBSHook.log("body masks: " + sub + " comes from " + r + ", " + skin
                                + " from " + skinRoot + " - not the same mod, the game's masks stay");
                        break;
                    }
                }
                dirFor.put(key, d);
                if (!d.isEmpty()) RBSHook.log("body masks: " + skin + " comes with its own part masks (" + skinRoot + "/" + d
                        + ") - clothes hide that skin by those");
            }
            return d.isEmpty() ? null : d;
        }
    }

    /** the mask's Texture (loading), or null when the mod has no such file */
    private static Object texture(String path) throws Exception {
        synchronized (textures) {
            Object t = textures.get(path);
            if (t == MISSING) return null;
            if (t != null) return t;
            t = modRoot(path) == null ? null : getShared.invoke(null, path, mmFlags.invoke(modelManager));
            textures.put(path, t == null ? MISSING : t);
            return t;
        }
    }

    private static boolean usable(Object tex) throws Exception {
        return tex != null && (Boolean) texReady.invoke(tex) && !(Boolean) texFailure.invoke(tex);
    }

    /** after ModelInstanceTextureCreator.init(HumanVisual, ItemVisuals, ModelInstance): the masks load with the skin */
    @SuppressWarnings("unchecked")
    static void afterInit(Object creator) {
        try {
            if (!init(creator.getClass().getClassLoader())) return;
            Object data = fChrData.get(creator);
            String dir = dirFor(data == null ? null : (String) fBaseTexture.get(data));
            if (dir == null) {
                creators.remove(creator);                          // a creator is reused: another skin now
                return;
            }
            creators.put(creator, dir);
            List<Object> wait = (List<Object>) fNotReady.get(creator);
            for (String p : PARTS) {
                Object t = texture(dir + p + ".png");
                if (t != null && !(Boolean) texFailure.invoke(t) && !(Boolean) texReady.invoke(t)) wait.add(t);
            }
        } catch (Throwable t) {
            warn("body masks (init) failed: " + t);
        }
    }

    /** before SmartTexture.calculate(): a character texture from such a skin gets the mod's masks */
    @SuppressWarnings("unchecked")
    static void beforeCalculate(Object smart) {
        try {
            if (!init(smart.getClass().getClassLoader()) || !charSmartClass.isInstance(smart)) return;
            List<Object> cmds = (List<Object>) fCommands.get(smart);
            if (cmds.isEmpty()) return;
            boolean masked = false;
            for (Object c : cmds) if (fCmdMask.get(c) != null) { masked = true; break; }
            if (!masked) return;                                   // the first step (unmasked), or nothing worn
            String dir = dirOf(smart);
            if (dir == null) {                                     // a skin drawn through masks itself (not the game's way now)
                Object skin = fCmdTex.get(cmds.get(0));
                dir = skin == null ? null : dirFor((String) texName.invoke(skin));
            }
            if (dir == null) return;
            int n = 0, left = 0;
            for (Object c : cmds) {
                Object m = fCmdMask.get(c);
                if (m == null) continue;
                String part = partOf(m);
                if (part == null) continue;
                Object t = texture(dir + part);
                if (usable(t)) {
                    fCmdMask.set(c, t);
                    n++;
                } else if (t != null) left++;
            }
            if ((n > 0 || left > 0) && swapLogs++ < 4)
                RBSHook.log("body masks: " + n + " layer(s) of a character's texture drawn through " + dir + (left > 0
                        ? " (" + left + " still loading - the game's for now)" : ""));
        } catch (Throwable t) {
            warn("body masks failed: " + t);
        }
    }

    /** the masks folder of the creator whose model's texture this is, or null */
    private static String dirOf(Object smart) throws Exception {
        synchronized (creators) {
            for (Map.Entry<Object, String> e : creators.entrySet()) {
                Object data = fChrData.get(e.getKey());
                Object mi = data == null ? null : fDataMi.get(data);
                if (mi != null && fMiTex.get(mi) == smart) return e.getValue();
            }
        }
        return null;
    }

    /**
     * "Head.png" for one of the game's body masks (media/textures/Body/Masks/Head.png, or the same named without the
     * folders' start or the extension), else null. By name only: asking for the game's masks ourselves could load them
     * with other texture flags than the game's.
     */
    private static String partOf(Object mask) throws Exception {
        String p = gameMasks.get(mask);
        if (p != null) return p.isEmpty() ? null : p;
        String name = (String) texName.invoke(mask);
        String part = null;
        if (name != null) {
            Matcher mm = GAME_MASK.matcher(name.replace('\\', '/'));
            if (mm.find()) {
                for (String q : PARTS) if (q.equalsIgnoreCase(mm.group(1))) part = q + ".png";
            }
        }
        gameMasks.put(mask, part == null ? "" : part);
        if (nameLogs++ < 3) RBSHook.log("body masks: a mask layer named '" + name + "' -> " + (part == null ? "not one of the game's body masks" : part));
        return part;
    }

    private static int nameLogs;

    private static void warn(String s) {
        if (logged++ < 5) RBSHook.log("WARNING " + s);
    }
}
