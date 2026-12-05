package rbs;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;

/**
 * Real Body Shape's add-on mods that hold no files of their own for the patch, only a switch in the mod list: whether
 * they are on is read from the game's list of active mods (ZomboidFileSystem.getModIDs, what Lua's getActivatedMods
 * gives), every 2 s - turning one on or off in the main menu needs no restart.
 *
 * - Real Body Shape - Anthro Survivors Body (RealBodyShapeAnthro, 2026-12-04): bodies worn as clothes (Anthro
 *   Survivors' fur bodies) follow the body even without Other Mods' Clothes (PlayerFit), and their tails sway (Tail).
 */
final class AddOns {
    static final String ANTHRO = "RealBodyShapeAnthro";

    private static volatile boolean anthro, failed, said;
    private static volatile long nextAt;
    private static Object fileSystem;
    private static Method getModIds;

    private AddOns() {}

    /** the Anthro Survivors Body add-on is in the mod list */
    static boolean anthro() {
        refresh();
        return anthro;
    }

    private static synchronized void refresh() {
        long now = System.nanoTime();
        if (failed || now < nextAt) return;
        nextAt = now + 2_000_000_000L;
        try {
            if (getModIds == null) {
                Class<?> c = Class.forName("zombie.ZomboidFileSystem", false, AddOns.class.getClassLoader());
                fileSystem = c.getField("instance").get(null);
                getModIds = c.getMethod("getModIDs");
            }
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("add-ons: cannot read the game's list of active mods, the Anthro Survivors Body add-on stays off: " + e);
            return;
        }
        try {
            Object l = getModIds.invoke(fileSystem);
            boolean a = false;
            if (l instanceof List) {
                for (Object o : new ArrayList<Object>((List<?>) l)) {
                    String s = o == null ? "" : o.toString();
                    if (s.equals(ANTHRO) || s.endsWith("\\" + ANTHRO)) a = true;
                }
            }
            if (a != anthro || !said) {
                said = true;
                anthro = a;
                if (a) RBSHook.log("add-ons: Anthro Survivors Body on - bodies worn as clothes follow the body, their tails sway");
                else RBSHook.log("add-ons: Anthro Survivors Body not in the mod list");
            }
        } catch (ConcurrentModificationException e) {
            nextAt = 0;                                         // the list was being changed: again next time
        } catch (Throwable e) {
            RBSHook.warn("add-ons: reading the active mods: " + e);
        }
    }
}
