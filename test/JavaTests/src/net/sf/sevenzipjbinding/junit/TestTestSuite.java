package net.sf.sevenzipjbinding.junit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Guard: every JUnit test class in the source tree must be registered in at least one {@link AllTestSuite}
 * bundle, or it silently never runs.
 * <p>
 * It builds the set of all classes registered across every bundle, then walks {@code src/} and, for each
 * concrete public class that declares an {@code @Test} method (including {@code static} nested classes),
 * checks that it is in that set. A class that is missing fails this test, with a ready-to-paste
 * {@code <Class>.class,} line, so a newly added test can never be forgotten again.
 * <p>
 * This test is itself registered in a bundle (see {@link AllTestSuite}); if it were not, it could not catch
 * its own omission.
 *
 * @author Boris Brodski
 */
public class TestTestSuite {
    private final List<String> missingClasses = new ArrayList<String>();

    @org.junit.Test
    public void testTestSuite() throws Exception {
        Set<String> classNameSet = new HashSet<String>();
        // Read the registered classes straight from the bundles. Deliberately NOT via AllTestSuite.suite(),
        // which honours -DSINGLEBUNDLE: when this test runs inside a ctest bundle that property is set, and
        // suite() would then return only that one bundle, making every other test look unregistered.
        for (Class<?>[] bundle : AllTestSuite.tests.values()) {
            for (Class<?> testClass : bundle) {
                String className = testClass.getName().replace('$', '.');
                assertFalse("Class '" + className + "' is registered in AllTestSuite more than once",
                        classNameSet.contains(className));
                classNameSet.add(className);
            }
        }

        System.out.println("Tests registered across AllTestSuite bundles: " + classNameSet.size());

        File sourceDir = new File("src");
        assertTrue("Directory '" + sourceDir.getAbsolutePath() + "' doesn't exist (run from test/JavaTests)",
                sourceDir.exists() && sourceDir.isDirectory());

        process(sourceDir, null, classNameSet);

        if (!missingClasses.isEmpty()) {
            Collections.sort(missingClasses);
            System.out.println("Some test classes are not registered in any AllTestSuite bundle. Add them:");
            for (String missing : missingClasses) {
                System.out.println("   " + missing + ".class, //");
            }
            fail(missingClasses.size() + " test class(es) not registered in any AllTestSuite bundle. First: "
                    + missingClasses.get(0));
        }
    }

    private void process(File dir, String packageName, Set<String> classNameSet) throws Exception {
        File[] listFiles = dir.listFiles();
        if (listFiles == null) {
            return;
        }
        for (File item : listFiles) {
            if (item.getName().startsWith(".")) {
                continue;
            }
            if (item.isDirectory()) {
                process(item, (packageName == null ? "" : packageName + ".") + item.getName(), classNameSet);
            } else if (packageName != null && item.getName().endsWith(".java")) {
                String className = packageName + "." + item.getName().substring(0, item.getName().length() - 5);
                try {
                    processClass(Class.forName(className), classNameSet);
                } catch (ClassNotFoundException e) {
                    System.out.println("WARNING: class not found for " + item.getName());
                } catch (Throwable t) {
                    // A class whose static initializer fails to load cannot run as a test anyway; warn and
                    // move on rather than masking the real registration gaps with a load error.
                    System.out.println("WARNING: cannot load " + className + ": " + t);
                }
            }
        }
    }

    private void processClass(Class<?> clazz, Set<String> classNameSet) {
        if (!clazz.equals(getClass()) && isConcreteTest(clazz)
                && !classNameSet.remove(clazz.getCanonicalName())) {
            missingClasses.add(clazz.getCanonicalName());
        }
        for (Class<?> nested : clazz.getDeclaredClasses()) {
            if (Modifier.isStatic(nested.getModifiers())) {
                processClass(nested, classNameSet);
            }
        }
    }

    /** A class that JUnit would actually run on its own: concrete, public, with at least one {@code @Test}. */
    private static boolean isConcreteTest(Class<?> clazz) {
        if (Modifier.isAbstract(clazz.getModifiers()) || !Modifier.isPublic(clazz.getModifiers())) {
            return false;
        }
        for (Method method : clazz.getMethods()) {
            if (method.getAnnotation(org.junit.Test.class) != null) {
                return true;
            }
        }
        return false;
    }
}
