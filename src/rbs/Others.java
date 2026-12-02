package rbs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Other players in multiplayer, and other mods' people made as players in single player (part of "Real Body Shape -
 * Zombie Bodies").
 * Every machine reshapes only its own player, by rewriting the shared body model the game draws for everyone of that
 * sex: without this, every other player of the same sex wore our own shape, and those of the other sex the vanilla
 * one. The mod's Lua sends each player's weight through the server and writes it into the other players' characters
 * on this machine (ModData RBS_Weight in kg, RBS_BodyVariant 0 thin .. 3 obese). Here those players get the body
 * variant of that weight (the zombies' Thin / Normal / Fat / Obese bodies), their clothes the untouched copies fitted
 * to it ({@link Clean}, {@link Fit}), and their belly bounces by their own weight ({@link Jiggle}).
 * A player whose weight has not arrived yet gets the Normal body, never ours. Only on a multiplayer client, and only
 * for real players of the server (an online id): previews, mannequins and the local players are never touched.
 * <p>
 * Single player (2026-12-03, Kiry on the Tomb add-on's page asked for Last Ones Standing; the user: "ลุยคับ"): a mod
 * whose people are players (IsoPlayer.new, the game's NPC flag set - not useless zombies like Stay With Me) had
 * every one of them of our player's sex in our player's shape. Those people get the same: the variant body of their
 * own weight, read from their own nutrition (they eat and burn like the player), and the HD add-on's body when it is
 * there (as the zombies). Their body changes with their weight (the model rebuilt when the variant changes).
 */
final class Others {
    private static volatile boolean failed, ready;
    private static Class<?> playerClass;
    private static Method isLocal, onlineId, isAnimal, isFemale, modData, rawget, npcFlag, nutrition, nutWeight, resetNext,
            plVisual;
    private static Field clientFlag;
    /** character -> {variant, weight kg (-1 unknown), expiry ns}; the last value seen is kept if the tag goes away */
    private static final Map<Object, Object[]> cache = Collections.synchronizedMap(new WeakHashMap<>());
    /** character -> false when another mod chose its body (it keeps that body, no clothes fit) */
    private static final Map<Object, Boolean> kept = Collections.synchronizedMap(new WeakHashMap<>());
    private static int diag;

    /** a weight's body (index of RBSHook.NAMES), as RealBodyShapeOthers.lua sends it for players */
    static final float[] VARIANT_UP_TO = { 60f, 81.5f, 110f };

    private Others() {}

    /** another player of the server on this client, or another mod's person in single player (not one of ours, not an
     *  animal, not a preview) */
    static boolean isOther(Object chr) {
        if (chr == null || failed) return false;
        if (!ready) init();
        if (failed || !playerClass.isInstance(chr)) return false;
        try {
            if (!clientFlag.getBoolean(null)) return npcPerson(chr);   // single player: another mod's person only
            if ((Boolean) isLocal.invoke(chr)) return false;
            if (((Number) onlineId.invoke(chr)).intValue() < 0) return false;
            return !(Boolean) isAnimal.invoke(chr);
        } catch (Throwable e) {
            return false;
        }
    }

    /** single player: a player character that is not ours and carries the game's NPC flag (a mod's person) */
    private static boolean npcPerson(Object chr) throws Exception {
        if (npcFlag == null || (Boolean) isLocal.invoke(chr) || (Boolean) isAnimal.invoke(chr)) return false;
        return (Boolean) npcFlag.invoke(chr);
    }

    /** another mod's person in single player (its weight is its own, not sent from another machine) */
    static boolean isNpcPerson(Object chr) {
        if (!isOther(chr)) return false;
        try {
            return !clientFlag.getBoolean(null);
        } catch (Throwable e) {
            return false;
        }
    }

    static boolean isFemale(Object chr) throws Exception {
        return (Boolean) isFemale.invoke(chr);
    }

    /** body variant of another player (index of RBSHook.NAMES): what the Lua tagged, Normal until then; a mod's
     *  person: the body it draws now (its clothes, belly and arms follow that one until the model is built again) */
    static int variant(Object chr) {
        Object[] e = entry(chr);
        Integer d = drawn.get(chr);
        return d != null ? d : (Integer) e[0];
    }

    /** the body to build a person's model with: the one of its weight now */
    static int bodyVariant(Object chr) {
        return (Integer) entry(chr)[0];
    }

    /** a person's model was built with this body (RBSHook.otherPlayerModel, the main thread): its clothes, belly,
     *  arms and later its corpse follow it */
    static void noteDrawn(Object chr, int v) {
        drawn.put(chr, v);
        pending.remove(chr);
        noteLooks(chr, v);
    }

    /**
     * The persons whose weight moved into another body since their model was built: rebuilt now. Only on the main
     * thread (from ModelManager.getBodyModel, which the game calls in ModelManager.Add / Reset): the game's list of
     * models to reset is a plain ArrayList it walks by index there, while entry() may run on an animation thread.
     */
    static void flushResets() {
        if (pending.isEmpty() || resetNext == null) return;
        Object[] all;
        synchronized (pending) {
            all = pending.toArray();
            pending.clear();
        }
        for (Object chr : all) {
            try {
                resetNext.invoke(chr);
            } catch (Throwable ignored) {}
        }
    }

    /** person -> the body its model was built with */
    private static final Map<Object, Integer> drawn = Collections.synchronizedMap(new WeakHashMap<>());
    /** persons whose model waits to be built again (flushResets) */
    private static final java.util.Set<Object> pending = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /** weight of another player in kg as their machine sent it, -1 while unknown */
    static float weight(Object chr) {
        Object[] e = entry(chr);
        return (Float) e[1];
    }

    /** this other player draws a variant body (the hook gave it one), so its clothes and belly follow that body */
    static boolean wearsVariant(Object chr) {
        if (!isOther(chr) || !RBSHook.othersEnabled()) return false;
        return !Boolean.FALSE.equals(kept.get(chr));
    }

    static void keep(Object chr, boolean ours) {
        if (chr != null) kept.put(chr, ours);
    }

    /**
     * The body a mod's person wore alive, for a visual that is not that person (its corpse - the game copies the
     * looks into the dead body - or a UI preview of it): {female, variant} when the looks are a person's seen alive
     * this session, else null. Never a zombie's, never our own player's (whose looks could match by chance).
     */
    static Object[] looksOf(Object visual) {
        if (visual == null || byLooks.isEmpty()) return null;
        long now = System.nanoTime();
        Object[] c = looksCache.get(visual);
        if (c != null && now < (Long) c[1]) return (Object[]) c[0];
        Object[] r = null;
        try {
            if (RBSHook.isHumanVisual(visual) && !RBSHook.isZombieVisual(visual)) {
                Object owner = RBSHook.visualOwner(visual);
                boolean ours = owner != null && playerClass.isInstance(owner) && (Boolean) isLocal.invoke(owner);
                if (!ours) r = byLooks.get(RBSHook.visualHash(visual));
            }
        } catch (Throwable e) {
            r = null;
        }
        looksCache.put(visual, new Object[]{ r, now + 2_000_000_000L });
        return r;
    }

    /** looks hash -> {female, variant} of the mods' people seen alive (the newest 512) */
    private static final Map<Integer, Object[]> byLooks = Collections.synchronizedMap(new java.util.LinkedHashMap<Integer, Object[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Object[]> e) {
            return size() > 512;
        }
    });
    private static final Map<Object, Object[]> looksCache = Collections.synchronizedMap(new WeakHashMap<>());

    private static void noteLooks(Object chr, int v) {
        try {
            Object visual = plVisual == null ? null : plVisual.invoke(chr);
            if (visual != null) byLooks.put(RBSHook.visualHash(visual), new Object[]{ isFemale(chr), v });
        } catch (Throwable ignored) {}
    }

    static int variantForKg(float kg) {
        for (int i = 0; i < VARIANT_UP_TO.length; i++) if (kg < VARIANT_UP_TO[i]) return i;
        return VARIANT_UP_TO.length;
    }

    private static Object[] entry(Object chr) {
        long now = System.nanoTime();
        Object[] e = cache.get(chr);
        if (e != null && now < (Long) e[2]) return e;
        int v = e == null ? 1 : (Integer) e[0];
        float w = e == null ? -1f : (Float) e[1];
        boolean npc = isNpcPerson(chr);
        try {
            if (npc) {
                Object n = nutrition == null ? null : nutrition.invoke(chr);
                if (n != null) {
                    float kg = ((Number) nutWeight.invoke(n)).floatValue();
                    if (kg > 0) {
                        w = kg;
                        v = variantForKg(kg);
                    }
                }
            } else {
                Object t = modData.invoke(chr);
                if (t != null) {
                    Object tv = rawget.invoke(t, "RBS_BodyVariant");
                    Object tw = rawget.invoke(t, "RBS_Weight");
                    if (tv instanceof Number) {
                        int n = ((Number) tv).intValue();
                        if (n >= 0 && n < RBSHook.NAMES.length) v = n;
                    }
                    if (tw instanceof Number) w = ((Number) tw).floatValue();
                }
            }
        } catch (Throwable ex) {
            // keep what we had
        }
        Object[] r = { v, w, now + 1_000_000_000L };
        cache.put(chr, r);
        if (e == null || (Integer) e[0] != v) note(chr, v, w, npc);
        // a person's weight crossed into another body: the game asks for the body again only when the model is built
        // again (the Lua does this for other players when their weight arrives) - asked for on the main thread
        if (npc) {
            Integer d = drawn.get(chr);
            if (d != null && d != v) pending.add(chr);
        }
        return r;
    }

    private static void note(Object chr, int v, float w, boolean npc) {
        if (diag >= 12) return;
        diag++;
        String who = "?";
        try {
            who = npc ? "another mod's person" : "other player " + onlineId.invoke(chr);
        } catch (Throwable ignored) {}
        RBSHook.log(who + ": " + RBSHook.NAMES[v] + " body"
                + (w > 0 ? String.format(Locale.ROOT, " (%.1f kg)", w) : npc ? " (its weight unknown)" : " (weight not received yet)"));
    }

    private static synchronized void init() {
        if (ready || failed) return;
        try {
            ClassLoader cl = Others.class.getClassLoader();
            playerClass = Class.forName("zombie.characters.IsoPlayer", false, cl);
            Class<?> igc = Class.forName("zombie.characters.IsoGameCharacter", false, cl);
            Class<?> obj = Class.forName("zombie.iso.IsoObject", false, cl);
            Class<?> kt = Class.forName("se.krka.kahlua.vm.KahluaTable", false, cl);
            Class<?> client = Class.forName("zombie.network.GameClient", false, cl);
            isLocal = playerClass.getMethod("isLocalPlayer");
            onlineId = playerClass.getMethod("getOnlineID");
            isAnimal = igc.getMethod("isAnimal");
            isFemale = igc.getMethod("isFemale");
            modData = obj.getMethod("getModData");
            rawget = kt.getMethod("rawget", Object.class);
            clientFlag = client.getField("client");
            // single player's people of other mods: without these the shared body stays as before
            try {
                npcFlag = igc.getMethod("isNpc");
                nutrition = playerClass.getMethod("getNutrition");
                nutWeight = nutrition.getReturnType().getMethod("getWeight");
                resetNext = igc.getMethod("resetModelNextFrame");
                plVisual = playerClass.getMethod("getHumanVisual");
            } catch (Throwable e) {
                npcFlag = null;
                RBSHook.warn("other mods' people: not found in this game version (" + e + ") - they keep the shared body");
            }
            ready = true;
        } catch (Throwable e) {
            failed = true;
            RBSHook.warn("other players: init failed, they keep the shared body: " + e);
        }
    }
}
