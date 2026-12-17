package rbs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * End-user installer (no Python, no JDK: runs on the game's own jre64):
 *
 *   java -cp "rbs_agent.jar;<game>/projectzomboid.jar" rbs.MakePatch install|uninstall|status <game dir>
 *
 * install  : patches the game classes in RBSAgent.SPECS from the user's own projectzomboid.jar (never redistributed),
 *            verifies them with the JVM, writes them to the folder ~/Zomboid/RealBodyShape/patch and lists first in
 *            the "classpath" of <game>/ProjectZomboid64.json (backup: ProjectZomboid64.json.rbs_backup):
 *              1. rbs_core.jar inside the Real Body Shape Workshop item (our code: Steam keeps it up to date, so a new
 *                 version of the mod needs no new download here - 2026-11-24, "load github once")
 *              2. the patch folder: the patched game classes, the rest of their packages, and a copy of our code
 *                 from install time that is used when the Workshop item is not there (unsubscribed, not downloaded)
 *            A folder, not a jar: a newer rbs_core.jar that patches more of the game rebuilds it itself (PatchUpdate;
 *            Windows locks a jar the game has open, not a folder's files) - in use from the next start.
 *            Always made whole beside the old one (patch.new) and then put in its place: nothing of an older game
 *            version stays behind in it (a class of the last version left there would be the one the game loads).
 * uninstall: removes the jar from the launcher config again (the game is back to normal).
 * status   : shows what is installed and whether the patch still matches the game version.
 * Nothing inside the game folder is modified except that one launcher config line.
 */
public final class MakePatch {
    static final String JAR_NAME = "rbs_patch.jar";
    static final String LAUNCHER = "ProjectZomboid64.json";

    public static void main(String[] a) throws Exception {
        String cmd = a.length > 0 ? a[0].toLowerCase() : "status";
        Path game = a.length > 1 ? Paths.get(a[1]) : findGame();
        // (the zip unpacked inside the game folder: rbs.bat passes "<game>\<zip folder>\.." - the Workshop's library is
        // found from the real folder)
        if (game != null) game = game.toAbsolutePath().normalize();
        if (game == null || !Files.exists(game.resolve("projectzomboid.jar"))) {
            System.out.println("ERROR: Project Zomboid folder not found (projectzomboid.jar). Pass it as the 2nd argument.");
            System.exit(2);
        }
        Path installDir = Paths.get(System.getProperty("user.home"), "Zomboid", "RealBodyShape");
        Path jar = installDir.resolve(JAR_NAME);
        Path launcher = game.resolve(LAUNCHER);
        System.out.println("game     : " + game);
        switch (cmd) {
            case "install":
                try {
                    install(game, installDir, jar, launcher);
                } catch (IOException | IllegalStateException e) {
                    System.out.println("ERROR: " + e.getMessage());
                    System.exit(3);
                }
                break;
            case "uninstall":
                uninstall(launcher);
                break;
            case "status":
                status(game, jar, launcher);
                break;
            default:
                System.out.println("usage: MakePatch install|uninstall|status [game dir]");
                System.exit(2);
        }
    }

    // ------------------------------------------------------------------ install
    static void install(Path game, Path installDir, Path jar, Path launcher) throws Exception {
        Path gameJar = game.resolve("projectzomboid.jar");
        Path dir = installDir.resolve(PATCH_DIR);
        Path made = buildPatchDir(gameJar, dir, ownClasses(), true);
        try {
            swapIn(made, dir);
        } catch (IOException e) {
            throw new IOException("the patch folder " + dir + " could not be replaced - close the game and run install.bat again (" + e + ")", e);
        }
        System.out.println("in place : " + dir);
        Path core = findCoreJar(game);
        System.out.println("our code : " + (core != null ? core + " (the Workshop item: updated by Steam)"
                : "not found in the Workshop item - the copy in the patch folder is used (subscribe to Real Body Shape, then run install again)"));
        List<String> entries = new ArrayList<>();
        if (core != null) entries.add(jarRef(core));
        entries.add(jarRef(dir));
        editLauncher(launcher, entries, true);
        System.out.println("DONE. Start the game, enable the mods 'Real Body Shape' and 'Real Body Shape - Zombie Bodies' (+ 'Zombie Dismemberment' if you like), then check console.txt for '[RBS hook] ready (classpath)'.");
        System.out.println("     New versions of Real Body Shape come with the Workshop item. When the GAME updates to a new version, the patch has to be installed again: get the newest download and run install.bat.");
    }

    static final String PATCH_DIR = "patch";
    static final String CORE_JAR = "rbs_core.jar";
    static final String WORKSHOP_ID = "3830730496";

    /** the patch folder (~/Zomboid/RealBodyShape/patch) */
    static Path patchDir() {
        return Paths.get(System.getProperty("user.home"), "Zomboid", "RealBodyShape", PATCH_DIR);
    }

    /**
     * makes the patch folder's next version whole beside it (patch.new, returned): the patched game classes, the other
     * classes of their packages, our own classes (the fallback copy), and what they were made from (source.sha256: the
     * game classes; specs.sha256: the patch's list of methods). {@link #swapIn} puts it in the folder's place - never
     * while the game runs: a package that was the game's (its signed jar) and gets classes from this unsigned folder
     * half way is refused by the JVM (SecurityException, the game closes). verify: check the new bytecode first
     */
    static Path buildPatchDir(Path gameJar, Path dir, Map<String, byte[]> own, boolean verify) throws Exception {
        Map<String, byte[]> patched = new HashMap<>();
        Map<String, byte[]> mates;
        List<String> hashes = new ArrayList<>();
        try (JarFile jf = new JarFile(gameJar.toFile())) {
            for (String cls : RBSAgent.targets()) {
                JarEntry e = jf.getJarEntry(cls + ".class");
                if (e == null && RBSAgent.mayBeMissing(cls)) {
                    System.out.println("skipped  : " + cls + " (not in this version of the game)");
                    continue;
                }
                if (e == null) throw new IOException("class " + cls + " not found in projectzomboid.jar (unsupported game version)");
                byte[] orig = jf.getInputStream(e).readAllBytes();
                patched.put(cls + ".class", RBSAgent.patchClass(cls, orig));
                hashes.add(cls + ".class=" + RBSHook.sha256(orig));
                System.out.println("patched  : " + cls + " (" + orig.length + " -> " + patched.get(cls + ".class").length + " bytes)");
            }
            mates = packageMates(jf, patched);
            for (Map.Entry<String, byte[]> e : mates.entrySet()) hashes.add(e.getKey() + "=" + RBSHook.sha256(e.getValue()));
            System.out.println("copied   : " + mates.size() + " other classes of the same packages, unchanged");
        }
        if (verify) verify(patched, gameJar);
        Map<String, byte[]> files = new HashMap<>(patched);
        files.putAll(mates);
        files.putAll(own);
        files.put("rbs/source.sha256", (String.join("\n", hashes) + "\n").getBytes(StandardCharsets.UTF_8));
        files.put("rbs/source.txt", (gameJar + "\nsize=" + Files.size(gameJar) + "\nmtime=" + Files.getLastModifiedTime(gameJar).toMillis() + "\n").getBytes(StandardCharsets.UTF_8));
        files.put("rbs/specs.sha256", (specsHash() + "\n").getBytes(StandardCharsets.UTF_8));
        Path made = stagedDir(dir);
        deleteTree(made);
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            Path f = made.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue());
        }
        Files.write(made.resolve(COMPLETE), (RBSAgent.VERSION + "\n").getBytes(StandardCharsets.UTF_8));      // last: it is whole
        System.out.println("written  : " + made + " (" + files.size() + " files)");
        return made;
    }

    /** in a finished patch folder only: written last */
    static final String COMPLETE = "rbs/complete.txt";

    /** where the patch folder's next version is made */
    static Path stagedDir(Path dir) {
        return dir.resolveSibling(dir.getFileName() + ".new");
    }

    /** the finished folder in the patch folder's place; the old one comes back when that fails */
    static void swapIn(Path made, Path dir) throws IOException {
        if (!Files.exists(made.resolve(COMPLETE))) throw new IOException(made + " is not complete");
        Path old = dir.resolveSibling(dir.getFileName() + ".old");
        deleteTree(old);
        boolean had = Files.exists(dir);
        if (had) Files.move(dir, old);
        try {
            Files.move(made, dir);
        } catch (IOException e) {
            if (had) Files.move(old, dir);
            throw e;
        }
        try {
            deleteTree(old);
        } catch (IOException ignored) {}                       // not on the classpath: only takes room until the next time
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        List<Path> all = new ArrayList<>();
        try (java.util.stream.Stream<Path> s = Files.walk(root)) {
            for (Path p : (Iterable<Path>) s::iterator) all.add(p);
        }
        for (int i = all.size() - 1; i >= 0; i--) Files.delete(all.get(i));
    }

    /** true when the folder was made from the classes the game has now (source.sha256): false after a game update */
    static boolean madeFrom(Path gameJar, Path dir) throws Exception {
        Path f = dir.resolve("rbs/source.sha256");
        if (!Files.exists(f)) return false;
        Set<String> have = new HashSet<>();
        for (String line : new String(Files.readAllBytes(f), StandardCharsets.UTF_8).split("\n")) if (line.indexOf('=') > 0) have.add(line.trim());
        Set<String> dirs = new HashSet<>();
        int n = 0;
        try (JarFile jf = new JarFile(gameJar.toFile())) {
            // (only the packages the folder holds: an older game has no mod storage, and zombie.Lua is not in it then)
            for (String t : RBSAgent.targets()) if (jf.getJarEntry(t + ".class") != null) dirs.add(t.substring(0, t.lastIndexOf('/')));
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry e = en.nextElement();
                String name = e.getName();
                int i = name.lastIndexOf('/');
                if (i <= 0 || !name.endsWith(".class") || !dirs.contains(name.substring(0, i))) continue;
                n++;
                if (!have.contains(name + "=" + RBSHook.sha256(jf.getInputStream(e).readAllBytes()))) return false;
            }
        }
        return n == have.size();
    }

    /** what the patch changes in the game (RBSAgent.SPECS), hashed: a newer rbs_core.jar with other methods rebuilds */
    static String specsHash() throws Exception {
        StringBuilder b = new StringBuilder();
        for (String[] spec : RBSAgent.SPECS) b.append(java.util.Arrays.toString(spec)).append('\n');
        return RBSHook.sha256(b.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** rbs_core.jar of the subscribed Workshop item (Steam's library with the game, then the others), else a local copy */
    static Path findCoreJar(Path game) {
        List<Path> libs = new ArrayList<>();
        Path abs = game.toAbsolutePath().normalize();
        Path steamapps = abs.getParent() == null ? null : abs.getParent().getParent();
        if (steamapps != null) {
            libs.add(steamapps);
            Path vdf = steamapps.resolve("libraryfolders.vdf");
            if (Files.exists(vdf)) {
                try {
                    Matcher m = Pattern.compile("\"path\"\\s*\"([^\"]+)\"").matcher(new String(Files.readAllBytes(vdf), StandardCharsets.UTF_8));
                    while (m.find()) libs.add(Paths.get(m.group(1).replace("\\\\", "\\")).resolve("steamapps"));
                } catch (IOException ignored) {}
            }
        }
        for (Path lib : libs) {
            Path f = lib.resolve("workshop/content/108600/" + WORKSHOP_ID + "/mods/RealBodyShape/42/media/java/" + CORE_JAR);
            if (Files.exists(f)) return f;
        }
        Path local = Paths.get(System.getProperty("user.home"), "Zomboid", "mods", "RealBodyShape", "42", "media", "java", CORE_JAR);
        return Files.exists(local) ? local : null;
    }

    /**
     * the other classes of each patched package, unchanged. projectzomboid.jar is signed since 42.22.2 and the JVM refuses a
     * package with classes from both a signed and an unsigned jar (SecurityException as the game starts), so this unsigned
     * jar, first on the classpath, must hold those packages whole
     */
    static Map<String, byte[]> packageMates(JarFile jf, Map<String, byte[]> patched) throws IOException {
        Set<String> dirs = new HashSet<>();
        for (String n : patched.keySet()) dirs.add(n.substring(0, n.lastIndexOf('/')));
        Map<String, byte[]> out = new HashMap<>();
        Enumeration<JarEntry> en = jf.entries();
        while (en.hasMoreElements()) {
            JarEntry e = en.nextElement();
            String n = e.getName();
            int i = n.lastIndexOf('/');
            if (i > 0 && n.endsWith(".class") && !patched.containsKey(n) && dirs.contains(n.substring(0, i))) out.put(n, jf.getInputStream(e).readAllBytes());
        }
        return out;
    }

    /**
     * define the patched classes, with the rest of the game jar, in one child loader and link them, so the JVM
     * verifier checks the new bytecode (see VerifyLoader)
     */
    static void verify(Map<String, byte[]> patched, Path gameJar) throws IOException {
        final Map<String, byte[]> byName = new HashMap<>();
        for (Map.Entry<String, byte[]> e : patched.entrySet())
            byName.put(e.getKey().replace(".class", "").replace('/', '.'), e.getValue());
        JarFile jf = new JarFile(gameJar.toFile());
        ClassLoader child = new VerifyLoader(jf, byName, MakePatch.class.getClassLoader());
        for (String cn : byName.keySet()) {
            try {
                Class<?> c = Class.forName(cn, false, child);
                int found = 0;
                for (Method m : c.getDeclaredMethods()) if (m.getName().endsWith("$rbs")) found++;
                if (found == 0) throw new IllegalStateException("renamed method missing in " + cn);
                System.out.println("verified : " + cn);
            } catch (VerifyError | ClassFormatError e) {
                // (no System.exit: PatchUpdate runs this inside the game)
                jf.close();
                throw new IllegalStateException("the JVM rejected the patched class " + cn + ": " + e);
            } catch (NoClassDefFoundError e) {
                System.out.println("verify   : skipped for " + cn + " (projectzomboid.jar not on the classpath: " + e.getMessage() + ")");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        jf.close();
    }

    /** our own rbs/*.class files, taken from wherever this program runs from (jar or build directory) */
    static Map<String, byte[]> ownClasses() throws IOException {
        Map<String, byte[]> out = new HashMap<>();
        URL loc = MakePatch.class.getProtectionDomain().getCodeSource().getLocation();
        File f;
        try { f = new File(loc.toURI()); } catch (Exception e) { f = new File(loc.getPath()); }
        if (f.isFile()) {
            try (JarFile jf = new JarFile(f)) {
                Enumeration<JarEntry> en = jf.entries();
                while (en.hasMoreElements()) {
                    JarEntry e = en.nextElement();
                    if (e.getName().startsWith("rbs/") && e.getName().endsWith(".class"))
                        out.put(e.getName(), jf.getInputStream(e).readAllBytes());
                }
            }
        } else {
            Path dir = f.toPath().resolve("rbs");
            try (var s = Files.list(dir)) {
                for (Path p : (Iterable<Path>) s::iterator)
                    if (p.toString().endsWith(".class")) out.put("rbs/" + p.getFileName(), Files.readAllBytes(p));
            }
        }
        if (out.isEmpty()) throw new IOException("cannot find rbs/*.class next to " + loc);
        return out;
    }

    static void put(ZipOutputStream z, String name, byte[] data) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(data);
        z.closeEntry();
    }

    // ------------------------------------------------------------------ launcher config
    static String jarRef(Path jar) {
        return jar.toAbsolutePath().toString().replace('\\', '/');
    }

    static void editLauncher(Path launcher, List<String> entries, boolean add) throws IOException {
        if (!Files.exists(launcher)) throw new IOException(launcher + " not found");
        String text = new String(Files.readAllBytes(launcher), StandardCharsets.UTF_8);
        Path backup = launcher.resolveSibling(LAUNCHER + ".rbs_backup");
        try {
            if (!Files.exists(backup)) Files.copy(launcher, backup, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (java.nio.file.AccessDeniedException e) {
            throw new IOException("Windows does not let this window write in " + launcher.getParent()
                    + " - right-click install.bat > Run as administrator", e);
        }
        String cleaned = removeOurs(text);
        if (add) {
            Matcher m = Pattern.compile("\"classpath\"\\s*:\\s*\\[").matcher(cleaned);
            if (!m.find()) throw new IOException("\"classpath\" array not found in " + launcher);
            int at = m.end();
            Matcher same = Pattern.compile("[ \\t]*(?=\")").matcher(cleaned);
            same.region(at, cleaned.length());
            if (same.lookingAt()) {
                // the array on one line (ZombieBuddy's installer writes it so): [ "ours", ".", ... ]
                at = same.end();
                StringBuilder ins = new StringBuilder();
                for (String e : entries) ins.append('"').append(e).append("\", ");
                cleaned = cleaned.substring(0, at) + ins + cleaned.substring(at);
            } else {
                // one entry per line (the game's own file)
                Matcher ind = Pattern.compile("\\r?\\n([ \\t]*)").matcher(cleaned);
                String indent = ind.find(at) ? ind.group(1) : "        ";
                String nl = cleaned.contains("\r\n") ? "\r\n" : "\n";
                StringBuilder ins = new StringBuilder();
                for (String e : entries) ins.append(nl).append(indent).append('"').append(e).append("\",");
                cleaned = cleaned.substring(0, at) + ins + cleaned.substring(at);
            }
        }
        if (!cleaned.equals(text)) {
            try {
                Files.write(launcher, cleaned.getBytes(StandardCharsets.UTF_8));
            } catch (java.nio.file.AccessDeniedException e) {
                // a game under Program Files with its rights narrowed: Windows lets only an administrator write there
                throw new IOException("Windows does not let this window change " + launcher
                        + " - right-click install.bat > Run as administrator", e);
            }
            System.out.println((add ? "launcher : " + String.join(" + ", entries) + " added first in \"classpath\" of " : "launcher : patch removed from ") + launcher);
            System.out.println("backup   : " + backup);
        } else {
            System.out.println("launcher : nothing to change in " + launcher);
        }
    }

    /**
     * drop our classpath entry and any old -javaagent entry, then repair a trailing comma before ']'. An entry on a
     * line of its own goes with its line; one inside a one-line array (ZombieBuddy's installer rewrites the file that
     * way, v6) goes with its comma.
     */
    static String removeOurs(String text) {
        String out = text;
        for (String ours : new String[]{"\"[^\"\\r\\n]*rbs_patch\\.jar\"", "\"-javaagent:[^\"\\r\\n]*rbs_agent\\.jar\"",
                "\"[^\"\\r\\n]*rbs_core\\.jar\"", "\"[^\"\\r\\n]*/Zomboid/RealBodyShape/patch/?\""}) {
            out = out.replaceAll("(?m)^[ \\t]*" + ours + "\\s*,?[ \\t]*\\r?\\n", "");
            out = out.replaceAll(ours + "[ \\t]*,[ \\t]*", "");        // first or middle of a one-line array
            out = out.replaceAll(",[ \\t]*" + ours, "");               // last of a one-line array
            out = out.replaceAll(ours, "");                            // the only one
        }
        out = out.replaceAll(",(\\s*)\\]", "$1]");
        return out;
    }

    static void uninstall(Path launcher) throws IOException {
        editLauncher(launcher, null, false);
        System.out.println("DONE. The game starts without the patch again (the jar in ~/Zomboid/RealBodyShape can stay).");
    }

    // ------------------------------------------------------------------ status
    static void status(Path game, Path jar, Path launcher) throws Exception {
        String text = Files.exists(launcher) ? new String(Files.readAllBytes(launcher), StandardCharsets.UTF_8) : "";
        boolean listed = text.contains("rbs_patch.jar") || text.contains("/Zomboid/RealBodyShape/patch");
        System.out.println("our code : " + (text.contains("rbs_core.jar") ? "the Workshop item's rbs_core.jar (updated by Steam)" : "the copy from install time"));
        if (Files.isDirectory(patchDir())) jar = patchDir();
        System.out.println("launcher : " + launcher + " -> " + (listed ? "patch listed in classpath" : "patch NOT installed"));
        if (text.contains("-javaagent:") && text.contains("rbs_agent.jar"))
            System.out.println("WARNING  : an old -javaagent line is still in vmArgs (the game would not start) - run uninstall then install");
        System.out.println("jar      : " + jar + " -> " + (Files.exists(jar) ? "present" : "missing"));
        if (Files.exists(jar)) {
            try (JarFile gj = new JarFile(game.resolve("projectzomboid.jar").toFile())) {
                byte[] src = null;
                if (Files.isDirectory(jar)) {
                    Path f = jar.resolve("rbs/source.sha256");
                    if (Files.exists(f)) src = Files.readAllBytes(f);
                } else {
                    try (JarFile jf = new JarFile(jar.toFile())) {
                        JarEntry e = jf.getJarEntry("rbs/source.sha256");
                        if (e != null) src = jf.getInputStream(e).readAllBytes();
                    }
                }
                List<String> stale = new ArrayList<>();
                int n = 0;
                if (src != null) {
                    for (String line : new String(src, StandardCharsets.UTF_8).split("\n")) {
                        int eq = line.indexOf('=');
                        if (eq < 0) continue;
                        n++;
                        JarEntry ge = gj.getJarEntry(line.substring(0, eq));
                        if (ge == null || !RBSHook.sha256(gj.getInputStream(ge).readAllBytes()).equals(line.substring(eq + 1).trim()))
                            stale.add(line.substring(0, eq));
                    }
                }
                // (made from an older game: the parts it did not have are missing without any of its classes being different)
                if (stale.isEmpty() && Files.isDirectory(jar) && !madeFrom(game.resolve("projectzomboid.jar"), jar)) stale.add("classes the game has now");
                System.out.println("version  : " + n + " classes " + (stale.isEmpty() ? "match the current game" : "STALE " + stale + " (the game updated - get the newest download and run install.bat)"));
            }
        }
        Path marker = Marker.path();
        System.out.println("marker   : " + marker + " -> " + (Files.exists(marker) ? new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).replace("\n", " ") : "absent (game not running, or patch never ran)"));
        Path mod = Paths.get(System.getProperty("user.home"), "Zomboid", "mods", "RealBodyShapeZombies", "mod.info");
        System.out.println("mod      : enable 'Real Body Shape - Zombie Bodies' in the game's mod list (it comes with the Real Body Shape Workshop item)"
                + (Files.exists(mod) ? " [also found in ~/Zomboid/mods]" : ""));
    }

    // ------------------------------------------------------------------ game folder
    static Path findGame() {
        List<Path> cands = new ArrayList<>();
        String prop = System.getProperty("pz.dir");
        if (prop != null) cands.add(Paths.get(prop));
        cands.add(Paths.get("").toAbsolutePath());
        cands.add(Paths.get("").toAbsolutePath().getParent());
        String steam = System.getProperty("steam.path");
        List<Path> libs = new ArrayList<>();
        if (steam != null) libs.add(Paths.get(steam));
        String pf86 = System.getenv("ProgramFiles(x86)");
        if (pf86 != null) libs.add(Paths.get(pf86, "Steam"));
        for (Path lib : new ArrayList<>(libs)) {
            Path vdf = lib.resolve("steamapps/libraryfolders.vdf");
            if (Files.exists(vdf)) {
                try {
                    Matcher m = Pattern.compile("\"path\"\\s*\"([^\"]+)\"").matcher(new String(Files.readAllBytes(vdf), StandardCharsets.UTF_8));
                    while (m.find()) libs.add(Paths.get(m.group(1).replace("\\\\", "\\")));
                } catch (IOException ignored) {}
            }
        }
        for (Path lib : libs) cands.add(lib.resolve("steamapps/common/ProjectZomboid"));
        for (Path c : cands) {
            if (c != null && Files.exists(c.resolve("projectzomboid.jar"))) return c;
        }
        return null;
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        in.transferTo(b);
        return b.toByteArray();
    }
}
