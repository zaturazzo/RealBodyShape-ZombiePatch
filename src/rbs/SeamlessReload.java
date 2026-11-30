package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A model file of ours reloaded during play is swapped in whole: the character never goes without its body.
 *
 * The game reloads a model file (our Lua's reloadModelsMatching, or its own watcher ~2 s after a write) with
 * AssetManager.reload(asset, params) = doUnload (the mesh is emptied: its vertex buffer gone, the asset EMPTY, every
 * model on it no longer ready) then doLoad (the file read again in the background, the new vertex buffer made on the
 * render thread some frames later). In between the character is drawn without that model: the body or a piece of
 * clothing blinks out for a few frames whenever Real Body Shape rebuilds it (user, 2026-11-30: dandark with Project
 * Viewpoint saw "the character glitch for a quick second when the body size updates"; the user: "อย่าให้กระพริบเยอะ",
 * then picked "change the body without loading the file anew").
 *
 * So for a mesh whose file is in a Real Body Shape folder (the files the Lua writes) that is ready, the reload loads the
 * file into a stand-in ModelMesh of its own instead - created like the manager creates one, never in its table - while
 * the real mesh keeps drawing as it was. When the stand-in has loaded (its onLoadedX: our afterMeshLoadedX), the real
 * mesh takes its vertex buffer on the render thread, after the game's own task that made it (that queue runs in
 * order), in one go between two frames: no empty frame, no new SkinningData, the model never leaves READY, nothing
 * reset. Its skeleton must be the same as the real mesh's (the files we write keep it); a file with another skeleton,
 * a mesh not ready yet, or any failure here: the game's own reload, as before.
 *
 * Guards (user: "guard fail"): nothing here throws into the game; the first unexpected error turns the swap off for the
 * session (the game's reload from then on) and that one change is reloaded the game's way right away; a stand-in that
 * never finishes (its file failed to load) or whose buffer never comes is dropped after a while and the mesh reloaded
 * the game's way on the main thread (reload / loaded both run there: the file task's callback comes from
 * FileSystemImpl.updateAsyncTransactions); the game's own reload, called from here, skips this class (a per-thread
 * flag). Nothing is added onto what a mesh had: every swap is a whole new buffer read from the file on disk, which the
 * Lua builds from the data set each time, never from the model in the game (unlike the zombie heights' re-entry).
 */
final class SeamlessReload {
    private SeamlessReload() {}

    private static final class Pending {
        final Object live, params;
        final long t0 = System.nanoTime();

        Pending(Object live, Object params) {
            this.live = live;
            this.params = params;
        }
    }

    /** stand-in -> what it is for, and the real mesh -> its newest stand-in (an older one still loading is dropped) */
    private static final Map<Object, Pending> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Object, Object> NEWEST = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final int RENDER_TRIES = 120;            // render-thread passes to wait for the stand-in's buffer

    private static final long STALE_NS = 20_000_000_000L;      // a stand-in still loading after this: dropped
    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();
    /** real meshes to reload the game's way on the main thread (a swap that failed on the render thread) */
    private static final java.util.List<Object[]> RETRY = Collections.synchronizedList(new java.util.ArrayList<>());
    private static volatile boolean ready, failed;
    private static Class<?> meshClass, meshManagerClass, meshParamsClass;
    private static Method createAsset, doLoad, assetIsReady, assetGetPath, setVertexBuffer, meshClear, queueRender;
    private static Field fVb, fHasVbo, fModCount, fFullPath, fSkin, fMin, fMax, fTransform, fSoftware, fX, fY, fZ;
    private static int swapped, fellBack, dropped;

    private static synchronized void init(Object mgr) throws Exception {
        if (ready) return;
        ClassLoader cl = mgr.getClass().getClassLoader();
        Class<?> am = Class.forName("zombie.asset.AssetManager", false, cl);
        Class<?> asset = Class.forName("zombie.asset.Asset", false, cl);
        Class<?> params = Class.forName("zombie.asset.AssetManager$AssetParams", false, cl);
        Class<?> path = Class.forName("zombie.asset.AssetPath", false, cl);
        meshClass = Class.forName("zombie.core.skinnedmodel.model.ModelMesh", false, cl);
        meshManagerClass = Class.forName("zombie.core.skinnedmodel.model.MeshAssetManager", false, cl);
        meshParamsClass = Class.forName("zombie.core.skinnedmodel.model.ModelMesh$MeshAssetParams", false, cl);
        createAsset = meshManagerClass.getDeclaredMethod("createAsset", path, params);
        createAsset.setAccessible(true);
        doLoad = am.getDeclaredMethod("doLoad", asset, params);
        doLoad.setAccessible(true);
        assetIsReady = asset.getMethod("isReady");
        assetGetPath = asset.getMethod("getPath");
        Class<?> vbo = Class.forName("zombie.core.skinnedmodel.model.VertexBufferObject", false, cl);
        setVertexBuffer = meshClass.getMethod("SetVertexBuffer", vbo);
        meshClear = meshClass.getMethod("clear");
        fVb = meshClass.getField("vb");
        fHasVbo = meshClass.getField("hasVbo");
        fModCount = meshClass.getField("modificationCount");
        fFullPath = meshClass.getField("fullPath");
        fSkin = meshClass.getField("skinningData");
        fMin = meshClass.getField("minXyz");
        fMax = meshClass.getField("maxXyz");
        fTransform = meshClass.getField("transform");
        fSoftware = meshClass.getField("softwareMesh");
        Class<?> v3 = fMin.getType();
        fX = v3.getField("x");
        fY = v3.getField("y");
        fZ = v3.getField("z");
        queueRender = Class.forName("zombie.core.opengl.RenderThread", false, cl).getMethod("queueInvokeOnRenderContext", Runnable.class);
        ready = true;
    }

    private static void fail(Throwable t) {
        failed = true;
        RBSHook.warn("swapping reloaded models in whole is off, a reload empties the model first as in the game (it may blink): " + t);
    }

    /** a file the Real Body Shape Lua writes (its mods' folders: the main mod, Tomb's add-on, the HD add-on ...) */
    private static boolean ours(String fullPath) {
        return fullPath != null && fullPath.toLowerCase(Locale.ROOT).contains("realbodyshape");
    }

    /**
     * AssetManager.reload(asset, params) is about to run: true = done here (the game's reload is skipped), false = the
     * game's way.
     */
    static boolean reload(Object mgr, Object asset, Object params) {
        if (Boolean.TRUE.equals(BYPASS.get()) || mgr == null || asset == null) return false;
        mainThreadChores();
        if (failed) return false;
        Object temp = null;
        try {
            init(mgr);
            if (!meshManagerClass.isInstance(mgr) || !meshClass.isInstance(asset)) return false;
            // the stand-in's load reads its params (isStatic, the animations mesh): none (reload(asset) passes null) = the
            // game's way, which keeps the mesh's own
            if (params == null || !meshParamsClass.isInstance(params)) return false;
            String full = (String) fFullPath.get(asset);
            if (!ours(full)) return false;
            if (!(Boolean) assetIsReady.invoke(asset)) return false;      // not loaded yet: nothing drawn to keep
            temp = createAsset.invoke(mgr, assetGetPath.invoke(asset), params);
            fFullPath.set(temp, full);
            Object older = NEWEST.put(asset, temp);
            if (older != null && PENDING.containsKey(older)) dropped++;  // still loading: dropped when it comes
            PENDING.put(temp, new Pending(asset, params));
            doLoad.invoke(mgr, temp, params);                             // the file task, as for any mesh
            return true;
        } catch (Throwable t) {
            if (temp != null) {
                PENDING.remove(temp);
                NEWEST.remove(asset);
            }
            fail(t);
            return false;
        }
    }

    /**
     * Main thread: swaps that failed on the render thread reloaded the game's way, stand-ins stuck loading dropped (their
     * mesh reloaded the game's way too)
     */
    private static void mainThreadChores() {
        try {
            if (!RETRY.isEmpty()) {
                Object[][] todo;
                synchronized (RETRY) {
                    todo = RETRY.toArray(new Object[0][]);
                    RETRY.clear();
                }
                for (Object[] r : todo) gameReload(r[0], r[1]);
            }
            if (PENDING.isEmpty()) return;
            long now = System.nanoTime();
            java.util.List<Map.Entry<Object, Pending>> stale = new java.util.ArrayList<>();
            synchronized (PENDING) {
                for (Map.Entry<Object, Pending> e : PENDING.entrySet()) {
                    if (now - e.getValue().t0 > STALE_NS) stale.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), e.getValue()));
                }
                for (Map.Entry<Object, Pending> e : stale) PENDING.remove(e.getKey());
            }
            for (Map.Entry<Object, Pending> e : stale) {
                Object live = e.getValue().live;
                if (NEWEST.remove(live, e.getKey())) {
                    RBSHook.warn("model " + shortPath(live) + ": its new file did not load - reloaded the game's way");
                    gameReload(live, e.getValue().params);
                }
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** a mesh's onLoadedX is over (any mesh: ours are the stand-ins this class made) */
    static void loaded(Object mesh) {
        if (mesh == null) return;
        if (!RETRY.isEmpty()) mainThreadChores();
        if (PENDING.isEmpty()) return;
        Pending p = PENDING.remove(mesh);
        if (p == null) return;
        Object live = p.live;
        try {
            if (failed) {                                                // turned off while it loaded: the game's way
                if (NEWEST.remove(live, mesh)) gameReload(live, p.params);
                render(new Discard(mesh, 0));
                return;
            }
            if (NEWEST.get(live) != mesh) {                              // a newer reload of the same file came meanwhile
                render(new Discard(mesh, 0));
                return;
            }
            Object a = fSkin.get(live), b = fSkin.get(mesh);
            if ((a == null) != (b == null) || (a != null && !KeepSkeleton.sameSkeletonOf(live, a, b))) {
                NEWEST.remove(live);
                render(new Discard(mesh, 0));
                fellBack++;
                RBSHook.log("model " + shortPath(live) + ": the file's skeleton changed - reloaded the game's way");
                gameReload(live, p.params);
                return;
            }
            render(new Swap(live, mesh, p.t0, p.params, 0));
        } catch (Throwable t) {
            NEWEST.remove(live);
            fail(t);
            gameReload(live, p.params);                                   // this change still shows, the game's way
        }
    }

    /** the game's own reload of that mesh, this call only */
    private static void gameReload(Object live, Object params) {
        try {
            Object mgr = meshManagerClass.getField("instance").get(null);
            Method r = Class.forName("zombie.asset.AssetManager", false, mgr.getClass().getClassLoader())
                    .getMethod("reload", Class.forName("zombie.asset.Asset", false, mgr.getClass().getClassLoader()),
                            Class.forName("zombie.asset.AssetManager$AssetParams", false, mgr.getClass().getClassLoader()));
            BYPASS.set(Boolean.TRUE);
            try {
                r.invoke(mgr, live, params);
            } finally {
                BYPASS.remove();
            }
        } catch (Throwable t) {
            RBSHook.warn("model " + shortPath(live) + " could not be reloaded: " + t);
        }
    }

    private static void render(Runnable r) throws Exception {
        queueRender.invoke(null, r);
    }

    private static String shortPath(Object mesh) {
        try {
            String s = (String) fFullPath.get(mesh);
            if (s == null) return String.valueOf(mesh);
            s = s.replace('\\', '/');
            int i = s.toLowerCase(Locale.ROOT).indexOf("/media/");
            return i >= 0 ? s.substring(i + 7) : s;
        } catch (Throwable t) {
            return String.valueOf(mesh);
        }
    }

    private static void copy3(Object from, Object to) throws IllegalAccessException {
        fX.setFloat(to, fX.getFloat(from));
        fY.setFloat(to, fY.getFloat(from));
        fZ.setFloat(to, fZ.getFloat(from));
    }

    /** on the render thread: the stand-in's buffer onto the real mesh, the old one freed (between two frames) */
    private static final class Swap implements Runnable {
        final Object live, temp, params;
        final long t0;
        final int tries;

        Swap(Object live, Object temp, long t0, Object params, int tries) {
            this.live = live;
            this.temp = temp;
            this.t0 = t0;
            this.params = params;
            this.tries = tries;
        }

        /** this swap given up: the mesh reloaded the game's way, on the main thread */
        private void giveUp() {
            if (NEWEST.remove(live, temp)) RETRY.add(new Object[]{ live, params });
            new Discard(temp, 0).run();
        }

        @Override
        public void run() {
            try {
                if (NEWEST.get(live) != temp) {                          // overtaken while waiting here
                    new Discard(temp, 0).run();
                    return;
                }
                Object vb = fVb.get(temp);
                if (vb == null) {                                        // the game's task for it has not run yet
                    if (tries < RENDER_TRIES) {
                        render(new Swap(live, temp, t0, params, tries + 1));
                    } else {
                        RBSHook.warn("model " + shortPath(live) + ": the new file's buffer never came - reloaded the game's way");
                        giveUp();
                    }
                    return;
                }
                if (fVb.get(live) == null) {                             // emptied meanwhile (the game unloaded it)
                    giveUp();
                    return;
                }
                fVb.set(temp, null);
                copy3(fMin.get(temp), fMin.get(live));
                copy3(fMax.get(temp), fMax.get(live));
                fTransform.set(live, fTransform.get(temp));
                Object sw = fSoftware.get(temp);
                if (sw != null) fSoftware.set(live, sw);
                setVertexBuffer.invoke(live, vb);                        // frees the old buffer, takes the new one
                fHasVbo.setBoolean(live, true);
                fModCount.setInt(live, fModCount.getInt(live) + 1);
                NEWEST.remove(live, temp);
                if (swapped++ < 5) {
                    RBSHook.log(String.format(Locale.ROOT, "model %s swapped in whole, no blink (%d ms after the reload; %d so far%s)",
                            shortPath(live), (System.nanoTime() - t0) / 1_000_000L, swapped,
                            dropped + fellBack > 0 ? ", " + dropped + " overtaken, " + fellBack + " the game's way" : ""));
                }
            } catch (Throwable t) {
                fail(t);
                try {
                    giveUp();
                } catch (Throwable ignored) {
                    // nothing more to do here: the next rebuild reloads it the game's way (swap off)
                }
            }
        }
    }

    /** on the render thread: a stand-in not used, its buffer freed once the game has made it */
    private static final class Discard implements Runnable {
        final Object temp;
        final int tries;

        Discard(Object temp, int tries) {
            this.temp = temp;
            this.tries = tries;
        }

        @Override
        public void run() {
            try {
                if (fVb.get(temp) == null && tries < RENDER_TRIES) {
                    render(new Discard(temp, tries + 1));
                    return;
                }
                meshClear.invoke(temp);
            } catch (Throwable t) {
                // a stand-in left to the garbage collector: its buffer stays until the game ends at worst
            }
        }
    }

    /** for the log / tests */
    static int[] counts() {
        return new int[]{ swapped, fellBack, dropped };
    }
}
