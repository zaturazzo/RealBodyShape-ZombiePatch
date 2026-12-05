package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * The mod's skin shading (muscle, six-pack, ribs: body visuals, RealBodyShapeSkin.lua) drawn only where the skin is
 * seen.
 * The game hides the skin under worn clothes by drawing it through the masks of the parts still seen; a texel left out
 * has alpha 0 and the model shader drops it. A character's items are walked from the last to the first, each given the
 * parts the ones before it left seen, and body visuals come last in that list - so they get every part, and their
 * texture went onto the hidden skin too. Their little alpha there kept those texels drawn, near clear but in front of
 * the clothes wherever the body reaches out of them (kit, 2026-12-05: see-through patches at the groin of trousers, only
 * with Fitness above 5 - the six-pack layer).
 *   ModelInstanceTextureCreator.init : the mod's layers take the skin's own mask (the parts seen at the end) and folder
 * The game's own body visuals (stubble...) are left as the game draws them.
 */
final class SkinLayers {
    /** the layers' textures: media/textures/Body/RBSSkin/RBS_* (muscle/install_skin.py TEX_DIR) */
    static final String MARK = "body/rbsskin/";

    private static volatile boolean failed, ready;
    private static Field fChrData, fItemData, fChrMask, fChrFolder, fItemBase, fItemMask, fItemFolder;
    private static Method copyFrom, contents;
    private static int logs, warns;

    private SkinLayers() {}

    private static boolean init(ClassLoader cl) {
        if (ready) return true;
        if (failed) return false;
        synchronized (SkinLayers.class) {
            if (ready) return true;
            try {
                Class<?> creator = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator", false, cl);
                Class<?> chr = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator$CharacterData", false, cl);
                Class<?> item = Class.forName("zombie.core.skinnedmodel.model.ModelInstanceTextureCreator$ItemData", false, cl);
                Class<?> mask = Class.forName("zombie.core.skinnedmodel.model.CharacterMask", false, cl);
                fChrData = open(creator, "chrData");
                fItemData = open(creator, "itemData");
                fChrMask = open(chr, "mask");
                fChrFolder = open(chr, "maskFolder");
                fItemBase = open(item, "baseTexture");
                fItemMask = open(item, "mask");
                fItemFolder = open(item, "maskFolder");
                copyFrom = mask.getMethod("copyFrom", mask);
                contents = mask.getMethod("contentsToString");
                ready = true;
                return true;
            } catch (Throwable t) {
                failed = true;
                RBSHook.log("skin shading: masks left to the game, its classes are not as expected: " + t);
                return false;
            }
        }
    }

    private static Field open(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** is this texture one of the mod's skin layers ("Body\RBSSkin\RBS_F_Abs1", any spelling) */
    static boolean ours(String baseTexture) {
        return baseTexture != null && baseTexture.replace('\\', '/').toLowerCase(Locale.ROOT).contains(MARK);
    }

    /** after ModelInstanceTextureCreator.init(HumanVisual, ItemVisuals, ModelInstance) */
    static void afterInit(Object creator) {
        try {
            if (!init(creator.getClass().getClassLoader())) return;
            Object data = fChrData.get(creator);
            if (data == null) return;
            Object seen = fChrMask.get(data);
            List<?> items = (List<?>) fItemData.get(creator);
            if (seen == null || items == null) return;
            int n = 0;
            for (Object it : items) {
                if (it == null || !ours((String) fItemBase.get(it))) continue;
                Object m = fItemMask.get(it);
                if (m == null) continue;
                copyFrom.invoke(m, seen);
                fItemFolder.set(it, fChrFolder.get(data));
                n++;
            }
            if (n > 0 && logs < 3) {
                logs++;
                RBSHook.log("skin shading: " + n + " layer(s) drawn only where the skin is seen (" + contents.invoke(seen) + ")");
            }
        } catch (Throwable t) {
            if (warns++ < 3) RBSHook.log("WARNING skin shading masks failed: " + t);
        }
    }
}
