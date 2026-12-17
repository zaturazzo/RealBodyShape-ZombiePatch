package rbs;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * ModStorage.writer(name) for the classpath build (6.17, the game 42.23+; the ZombieBuddy build has its own patch for
 * it since 6.13): the model files our Lua builds go into our mod's folder ({@link ModFiles}), every other name - and
 * every other mod's - is the game's as usual.
 *
 * In a class of its own, not in RBSHook: the patched ModStorage in the patch folder may run with an older rbs_core.jar
 * first on the classpath (a new download installed before Steam updated the Workshop item). That RBSHook does not have
 * this method, and every mod's settings would fail to be written; this class then comes from the folder's own copy.
 * For the same reason it uses nothing of ours but ModFiles' two public methods, and nothing of ours can make it fail.
 */
public final class StorageHook {
    private static volatile Method original;
    private static boolean warned;

    private StorageHook() {}

    public static Object storageWriter(Object storage, Object name) {
        try {
            if (name instanceof String && ModFiles.storageWriterEnter(storage, (String) name)) {
                Object w = ModFiles.storageWriterTaken();
                if (w != null) return w;
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.out.println("[RBS hook] WARNING: mod files: " + name + " left to the game's storage: " + t);
            }
        }
        Method o = original;
        try {
            if (o == null) {
                o = storage.getClass().getMethod(RBSAgent.RENAMED_STORAGE_WRITER, String.class);
                original = o;
            }
            return o.invoke(storage, name);
        } catch (InvocationTargetException e) {
            throw StorageHook.<RuntimeException>sneaky(e.getCause());      // the game's own answer to a name it refuses
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("RBS hook: the game's ModStorage.writer is missing", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
        throw (T) t;
    }
}
