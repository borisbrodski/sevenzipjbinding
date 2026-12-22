package net.sf.sevenzipjbinding.junit.jnitools;

/**
 * A class whose static initializer fails like one that runs while the Java heap is full: the first use throws the
 * {@link OutOfMemoryError}, every later use a {@link NoClassDefFoundError}. See {@link JNIToolsTest}.
 */
public final class JTestFailingInitClass {
    static final int VALUE = failInitialization();

    private static int failInitialization() {
        throw new OutOfMemoryError("Simulated: no Java heap left for the static initializer");
    }

    public JTestFailingInitClass() {
    }

    public JTestFailingInitClass(int i) {
    }

    public static String staticMethod(int i) {
        return "I = " + i;
    }
}
