package rbs;

import java.lang.reflect.Method;

/**
 * Offline check of classpath mode:  java -cp "rbs_patch.jar;projectzomboid.jar" rbs.CpCheck
 * Loads every patched class the way the game launcher would and reports where it came from and whether it is
 * patched. Exit code 0 = the patched copies shadow the game's classes.
 */
public final class CpCheck {
    public static void main(String[] a) throws Exception {
        int bad = 0;
        for (String[] spec : RBSAgent.SPECS) {
            String cn = spec[0].replace('/', '.');
            Class<?> c;
            try {
                c = Class.forName(cn, false, CpCheck.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                if (!RBSAgent.mayBeMissing(spec[0])) throw e;
                System.out.println(cn + ": not in this version of the game");
                continue;
            }
            System.out.println(cn + " from: " + c.getProtectionDomain().getCodeSource().getLocation());
            boolean orig = false, renamed = false;      // by name: the game may have other overloads of the method
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(spec[1])) orig = true;
                if (m.getName().equals(spec[3])) { System.out.println("  " + m.getName()); renamed = true; }
            }
            if (!orig || !renamed) { System.out.println("  FAILED: game's own class is used"); bad++; }
        }
        System.out.println(bad == 0 ? "OK: patched classes are first on the classpath" : "FAILED");
        System.exit(bad == 0 ? 0 : 1);
    }
}
