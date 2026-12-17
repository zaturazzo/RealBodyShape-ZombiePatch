package rbs;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The classpath patch keeps up with the Workshop item by itself (2026-11-24, user: "load github once").
 *
 * install.bat lists two things first on the game's classpath: rbs_core.jar inside the Workshop item (our code, which
 * Steam updates with the mod) and the patch folder ~/Zomboid/RealBodyShape/patch (the game classes patched on the
 * player's computer, plus a copy of our code from install time for when the item is not there). A new version of our
 * code therefore arrives with the mod; only when it patches other game methods than the folder was made for
 * (RBSAgent.SPECS, hashed into rbs/specs.sha256), or the game's own classes changed and it still starts, must the
 * folder be made again. That is done here, as the game starts, in the background, from the game's own
 * projectzomboid.jar, beside the folder in use (patch.new); it takes the folder's place as the game closes and is in
 * use from the next start. Not while the game runs (6.17): the new folder can hold packages the old one did not have
 * (zombie.Lua), and the JVM closes the game when a package it loaded from the signed game jar goes on from here.
 * Our code's copy in the folder is refreshed with it, so the fallback can always run what the patched classes call.
 * A game update that keeps the old folder from starting at all is out of reach here: the player installs again.
 *
 * The rule that makes this safe: the hook methods RBSHook offers the patched game classes are never removed or
 * changed, only new ones added - a folder made by an older version keeps working with a newer rbs_core.jar.
 */
final class PatchUpdate {
    private static volatile boolean started;

    private PatchUpdate() {}

    /** once, from RBSHook.init: the classpath build with the patch folder on the classpath and our code newer than it */
    static void checkLater() {
        if (started) return;
        started = true;
        if (!"rbs".equals(PatchUpdate.class.getPackageName()) || RBSAgent.agentActive) return;   // the classpath copy only
        Thread t = new Thread(PatchUpdate::check, "rbs-patch-update");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    static void check() {
        try {
            Path dir = MakePatch.patchDir();
            String cp = System.getProperty("java.class.path", "");
            if (!Files.isDirectory(dir) || !onClasspath(cp, dir)) return;        // an older jar install, or not ours
            // the Workshop item's jar gone from where install.bat found it (the game moved to another drive with Steam's
            // "Move install folder", the item unsubscribed): the copy in the folder runs, without the item's updates
            for (String e : cp.split(File.pathSeparator)) {
                if (e.toLowerCase().endsWith("rbs_core.jar") && !Files.exists(Paths.get(e)))
                    RBSHook.warn("the Workshop item's rbs_core.jar is no longer at " + e + " (the game moved, or the item was"
                            + " unsubscribed): the copy in the patch folder runs - run install.bat again to get the item's updates");
            }
            Path f = dir.resolve("rbs/specs.sha256");
            String have = Files.exists(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8).trim() : "";
            String want = MakePatch.specsHash();
            boolean sameSpecs = want.equals(have);
            Path gameJar = gameJar(cp);
            if (sameSpecs && (gameJar == null || MakePatch.madeFrom(gameJar, dir))) {
                RBSHook.log("patch folder up to date with our code and the game (" + codeSource() + ")");
                return;
            }
            if (gameJar == null) {
                RBSHook.warn("patch folder: our code patches other game methods than it was made for, but projectzomboid.jar is not on the classpath - run install.bat again");
                return;
            }
            RBSHook.log("patch folder: " + (sameSpecs ? "the game's classes changed since it was made"
                    : "our code (" + codeSource() + ") patches other game methods than the folder was made for") + " - making it again from " + gameJar);
            Path made = MakePatch.stagedDir(dir);
            if (ready(made, want, gameJar)) RBSHook.log("patch folder: the new one is there from last time (the game did not close normally)");
            else made = MakePatch.buildPatchDir(gameJar, dir, MakePatch.ownClasses(), true);
            swapAtExit(made, dir);
            RBSHook.log("patch folder made again: it takes the old one's place as the game closes - the new parts of the patch work from the next start");
            Marker.restart = true;
            Marker.write(true, "classpath", "patch folder made again for the new version - restart the game to use all of it");
        } catch (Throwable t) {
            RBSHook.warn("patch folder update failed (the patch works as installed; install.bat makes it again): " + t);
        }
    }

    /** a finished new folder for this code and this game, left by a run that did not get to put it in place */
    private static boolean ready(Path made, String specs, Path gameJar) {
        try {
            Path f = made.resolve("rbs/specs.sha256"), v = made.resolve(MakePatch.COMPLETE);
            return Files.exists(v) && Files.exists(f)
                    && RBSAgent.VERSION.equals(new String(Files.readAllBytes(v), StandardCharsets.UTF_8).trim())
                    && specs.equals(new String(Files.readAllBytes(f), StandardCharsets.UTF_8).trim())
                    && MakePatch.madeFrom(gameJar, made);
        } catch (Exception e) {
            return false;
        }
    }

    private static void swapAtExit(Path made, Path dir) {
        // (everything the swap needs is loaded now: our own code may be the folder's copy, gone for a moment during it)
        try {
            Class.forName("rbs.MakePatch", true, PatchUpdate.class.getClassLoader());
            MakePatch.deleteTree(dir.resolveSibling(dir.getFileName() + ".old"));
        } catch (Throwable ignored) {}
        Thread t = new Thread(() -> {
            try {
                MakePatch.swapIn(made, dir);
                System.out.println("[RBS hook] patch folder: the new one is in place for the next start");
            } catch (Throwable e) {
                System.out.println("[RBS hook] WARNING: patch folder: the new one could not be put in place (" + e
                        + ") - tried again the next time the game closes; install.bat does it too");
            }
        }, "rbs-patch-swap");
        Runtime.getRuntime().addShutdownHook(t);
    }

    static boolean onClasspath(String cp, Path dir) {
        String want = norm(dir.toAbsolutePath().toString());
        for (String e : cp.split(File.pathSeparator)) if (norm(Paths.get(e).toAbsolutePath().toString()).equals(want)) return true;
        return false;
    }

    static Path gameJar(String cp) {
        for (String e : cp.split(File.pathSeparator)) {
            if (e.toLowerCase().endsWith("projectzomboid.jar")) {
                Path p = Paths.get(e);
                if (!p.isAbsolute()) p = Paths.get(System.getProperty("user.dir")).resolve(p);
                if (Files.exists(p)) return p;
            }
        }
        Path here = Paths.get(System.getProperty("user.dir"), "projectzomboid.jar");
        return Files.exists(here) ? here : null;
    }

    static String codeSource() {
        try {
            return String.valueOf(PatchUpdate.class.getProtectionDomain().getCodeSource().getLocation());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String norm(String s) {
        String n = s.replace('\\', '/');
        while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        return n.toLowerCase();
    }
}
