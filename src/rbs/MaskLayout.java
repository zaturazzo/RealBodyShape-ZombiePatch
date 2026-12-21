package rbs;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Part masks for a body mod that paints its skin on its own layout (user's screenshot, 2026-12-20: a zombie on
 * Showcase's body with one trouser leg gone, only the shoe left, the waist open).
 * The game hides what is under a worn piece by drawing the piece below (and at the end the skin) only through the
 * masks of the parts still seen: media/textures/Body/Masks/&lt;Part&gt;.png, or a piece's own masks folder. The pictures
 * are drawn on the layout of the texture they cut. A body mod with its own skin layout replaces the game's masks with
 * its own for everyone - so the clothes of every other mod, painted on the game's layout, were cut by masks of another
 * layout: Showcase's left arm sits where the game paints the right leg, and a long-sleeved top took the trousers' right
 * leg and most of their waist (offline, all 27 trousers / skirts of three clothing mods lost 62-65 % under a top). The
 * other way round, a coat bringing its own masks on the game's layout cut the body mod's skin (head 67-70 % gone).
 * After ModelInstanceTextureCreator.init, while the skin comes from a mod that also replaced the game's masks, each
 * layer gets masks of its own texture's layout:
 * <ul>
 * <li>a layer whose texture is not that mod's (other mods' clothes, the game's own) but whose masks are: the game's own
 * pictures of that folder, read from the game's folder (else the game's Body/Masks; none -> left as it is)</li>
 * <li>a layer whose texture is that mod's (its skin, its clothes) but whose masks are not (another mod's coat): that
 * mod's Body/Masks</li>
 * </ul>
 * Nothing is copied: the game's own files are read where the game keeps them. A body mod that leaves the game's masks
 * alone (or the game's body) changes nothing here. Holes, blood and patches keep the game's way (smaller, not done).
 */
final class MaskLayout {
    static final String GAME_MASKS = "media/textures/Body/Masks";

    private static volatile boolean failed, ready;
    private static Field fChrData, fItemData, fNotReady, fChrBase, fChrMask, fChrFolder, fItemBase, fItemMask, fItemFolder;
    private static Method forEachVisible, isAll, isNothing, getShared, texReady, texFailure, fsGetString, mmFlags;
    private static Object fileSystem, modelManager;
    private static ThreadLocal<Boolean> ignoreMap;
    private static File gameDir;
    private static String gameDirLow;
    /** the game's own files: relative path (lowercase) -> is there */
    private static final Map<String, Boolean> inGame = new HashMap<>();
    private static final Map<String, Boolean> told = new HashMap<>();
    private static int logs, warns;

    private MaskLayout() {}

    @SuppressWarnings("unchecked")
    private static boolean init(ClassLoader cl) {
        if (ready) return true;
        if (failed) return false;
        synchronized (MaskLayout.class) {
            if (ready) return true;
            try {
                Class<?> creator = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator", false, cl);
                Class<?> chr = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator$CharacterData", false, cl);
                Class<?> item = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator$ItemData", false, cl);
                Class<?> mask = Class.forName("zombie.core.skinnedmodel.model.CharacterMask", false, cl);
                Class<?> tex = Class.forName("zombie.core.textures.Texture", false, cl);
                Class<?> zfs = Class.forName("zombie.ZomboidFileSystem", false, cl);
                Class<?> mm = Class.forName("zombie.core.skinnedmodel.ModelManager", false, cl);
                fChrData = open(creator, "chrData");
                fItemData = open(creator, "itemData");
                fNotReady = open(creator, "texturesNotReady");
                fChrBase = open(chr, "baseTexture");
                fChrMask = open(chr, "mask");
                fChrFolder = open(chr, "maskFolder");
                fItemBase = open(item, "baseTexture");
                fItemMask = open(item, "mask");
                fItemFolder = open(item, "maskFolder");
                forEachVisible = mask.getMethod("forEachVisible", Consumer.class);
                isAll = mask.getMethod("isAllVisible");
                isNothing = mask.getMethod("isNothingVisible");
                getShared = tex.getMethod("getSharedTexture", String.class, int.class);
                texReady = tex.getMethod("isReady");
                texFailure = tex.getMethod("isFailure");
                fileSystem = zfs.getField("instance").get(null);
                fsGetString = zfs.getMethod("getString", String.class);
                ignoreMap = (ThreadLocal<Boolean>) zfs.getField("ignoreActiveFileMap").get(fileSystem);
                Object base = zfs.getField("base").get(fileSystem);
                File dir = base == null ? null : (File) base.getClass().getField("absoluteFile").get(base);
                if (dir == null || !new File(dir, GAME_MASKS + "/Head.png").isFile()) {
                    File cwd = new File(System.getProperty("user.dir", "."));
                    dir = new File(cwd, GAME_MASKS + "/Head.png").isFile() ? cwd : null;
                }
                if (dir == null) throw new IllegalStateException("the game's own " + GAME_MASKS + " not found");
                // (absolute, not canonical: the game allows its own folder as it names it, a junction not resolved)
                gameDir = dir.getAbsoluteFile().toPath().normalize().toFile();
                gameDirLow = gameDir.getPath().replace('\\', '/').toLowerCase(Locale.ROOT);
                modelManager = mm.getField("instance").get(null);
                mmFlags = mm.getMethod("getTextureFlags");
                ready = true;
                return true;
            } catch (Throwable t) {
                failed = true;
                RBSHook.log("part masks: left to the game, its classes are not as expected: " + t);
                return false;
            }
        }
    }

    private static Field open(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /**
     * whose layout a file is drawn on: "" the game's own, else the mod it comes from (its Workshop item, else its
     * folder); null when there is no such file
     */
    static String layout(String rel) throws Exception {
        if (rel == null || rel.isEmpty()) return null;
        String r = rel.replace('\\', '/');
        Object s = fsGetString.invoke(fileSystem, r);
        String abs = s instanceof String ? ((String) s).replace('\\', '/') : r;
        String low = abs.toLowerCase(Locale.ROOT);
        if (low.startsWith(gameDirLow + "/")) return "";
        if (abs.equals(r)) return gameHas(r) ? "" : null;
        return modKey(low);
    }

    /** is this one of the game's own files (relative to the game's folder; asked once each) */
    private static boolean gameHas(String rel) {
        String key = rel.replace('\\', '/').toLowerCase(Locale.ROOT);
        synchronized (inGame) {
            Boolean there = inGame.get(key);
            if (there == null) {
                there = new File(gameDir, rel).isFile();
                if (inGame.size() > 4000) inGame.clear();
                inGame.put(key, there);
            }
            return there;
        }
    }

    /** a mod's key from one of its files (lowercase, "/"): its Workshop item, else its folder without the version one */
    static String modKey(String low) {
        int w = low.lastIndexOf("/108600/");
        if (w >= 0) {
            int e = low.indexOf('/', w + 8);
            if (e > w + 8) return "workshop " + low.substring(w + 8, e);
        }
        int m = low.lastIndexOf("/media/");
        if (m <= 0) return low;
        String dir = low.substring(0, m);
        int sl = dir.lastIndexOf('/');
        if (sl > 0 && dir.substring(sl + 1).matches("common|\\d[\\d.]*")) dir = dir.substring(0, sl);
        return dir;
    }

    /** the parts a mask leaves seen, as the game names their files (Chest, Waist, ...) */
    private static List<String> visible(Object mask) throws Exception {
        List<String> out = new ArrayList<>();
        Consumer<Object> add = p -> out.add(String.valueOf(p));
        forEachVisible.invoke(mask, add);
        return out;
    }

    /** whose layout a masks folder is drawn on (its first part file found), or null: none of the parts there */
    private static String folderLayout(String folder, List<String> parts) throws Exception {
        for (String p : parts) {
            String l = layout(folder + "/" + p + ".png");
            if (l != null) return l;
        }
        return null;
    }

    /** the game's own pictures of a masks folder (every part there), else the game's Body/Masks, else null */
    static String original(String folder, List<String> parts) {
        String f = folder.replace('\\', '/');
        if (f.startsWith("/") || f.contains(":")) return null;           // a full path already
        for (String d : new String[] { f, GAME_MASKS }) {
            boolean all = true;
            for (String p : parts) {
                if (!gameHas(d + "/" + p + ".png")) {
                    all = false;
                    break;
                }
            }
            if (all) return gameDir.getPath().replace('\\', '/') + "/" + d;
        }
        return null;
    }

    /**
     * a mask's Texture: one of the game's own files by its full name, read from there and not from the mod that
     * replaced it (the name the layer asks for later finds it among the loaded ones)
     */
    private static Object load(String name, boolean gameOwn) throws Exception {
        Object flags = mmFlags.invoke(modelManager);
        if (!gameOwn) return getShared.invoke(null, name, flags);
        Boolean prev = ignoreMap.get();
        ignoreMap.set(Boolean.TRUE);
        try {
            return getShared.invoke(null, name, flags);
        } finally {
            ignoreMap.set(prev);
        }
    }

    /** a layer's masks for its texture's layout; true when changed */
    @SuppressWarnings("unchecked")
    private static boolean fix(Object layer, Field fMask, Field fFolder, boolean bodyLayout, String body, List<Object> wait,
                               String what) throws Exception {
        Object mask = fMask.get(layer);
        Object f = fFolder.get(layer);
        if (mask == null || !(f instanceof String)) return false;
        String folder = (String) f;
        if (folder.equalsIgnoreCase("none") || (Boolean) isAll.invoke(mask) || (Boolean) isNothing.invoke(mask)) return false;
        List<String> parts = visible(mask);
        if (parts.isEmpty()) return false;
        String from = folderLayout(folder, parts);
        if (from == null) return false;
        String to = null;
        if (bodyLayout) {
            if (!from.equals(body)) to = GAME_MASKS;                     // the body mod's own
        } else if (from.equals(body)) {
            to = original(folder, parts);                                // the game's own
        }
        if (to == null || to.equalsIgnoreCase(folder)) return false;
        boolean gameOwn = !bodyLayout;
        List<Object> loaded = new ArrayList<>();
        for (String p : parts) {
            Object t = load(to + "/" + p + ".png", gameOwn);
            if (t == null || (Boolean) texFailure.invoke(t)) {
                if (warns++ < 5) RBSHook.log("WARNING part masks: " + to + "/" + p + ".png did not load - " + what + " keeps " + folder);
                return false;
            }
            loaded.add(t);
        }
        for (Object t : loaded) if (!(Boolean) texReady.invoke(t) && !wait.contains(t)) wait.add(t);
        fFolder.set(layer, to);
        String key = what + "|" + folder + "|" + to;
        synchronized (told) {
            if (!told.containsKey(key) && logs < 12) {
                told.put(key, Boolean.TRUE);
                logs++;
                RBSHook.log("part masks: " + what + " (" + (bodyLayout ? "the body's layout" : "the game's layout") + ") cut by "
                        + to + " instead of " + folder + " (" + String.join(" ", parts) + ")");
            }
        }
        return true;
    }

    /** after ModelInstanceTextureCreator.init(HumanVisual, ItemVisuals, ModelInstance) */
    @SuppressWarnings("unchecked")
    static void afterInit(Object creator) {
        try {
            if (!init(creator.getClass().getClassLoader())) return;
            Object data = fChrData.get(creator);
            if (data == null) return;
            String body = layout((String) fChrBase.get(data));
            // only for a skin from a mod that also replaced the game's masks (its own layout)
            if (body == null || body.isEmpty() || !body.equals(layout(GAME_MASKS + "/Head.png"))) return;
            synchronized (told) {
                if (!told.containsKey(body)) {
                    told.put(body, Boolean.TRUE);
                    RBSHook.log("part masks: " + body + " paints its skin on its own layout and replaces the game's part masks:"
                            + " other mods' clothes are cut by the game's own (" + gameDir + "), its skin and clothes by its own");
                }
            }
            List<Object> wait = (List<Object>) fNotReady.get(creator);
            fix(data, fChrMask, fChrFolder, true, body, wait, "the skin");
            List<Object> items = (List<Object>) fItemData.get(creator);
            if (items == null) return;
            synchronized (items) {
                for (Object it : items) {
                    if (it == null) continue;
                    String tex = (String) fItemBase.get(it);
                    String l = layout(tex);
                    if (l == null) continue;                              // no such texture: the game draws nothing anyway
                    fix(it, fItemMask, fItemFolder, l.equals(body), body, wait, tex);
                }
            }
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            if (warns++ < 5) RBSHook.log("WARNING part masks failed: " + c + (c.getStackTrace().length > 0 ? " at " + c.getStackTrace()[0] : ""));
        }
    }
}
