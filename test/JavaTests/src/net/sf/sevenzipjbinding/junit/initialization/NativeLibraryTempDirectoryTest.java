package net.sf.sevenzipjbinding.junit.initialization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipNativeInitializationException;

/**
 * Extraction of the native libraries into the temporary directory (<code>NativeLibraryExtractor</code>): several JVMs
 * at the same time, reuse, replacement of damaged or foreign directories, the fallback to a private directory and the
 * errors.
 * <p>
 * Initialization happens once per JVM, so every scenario runs in fresh child JVMs ({@link Child}). Several JVMs
 * extracting into the same empty directory at once crashed (SIGSEGV loading a library another JVM was rewriting) or
 * failed ("Directory ... couldn't be created") in about 2 % of the starts before.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeLibraryTempDirectoryTest {
    private static final String CHILD_OK = "CHILD-OK";
    private static final String CHILD_DIR = "CHILD-DIR ";
    private static final long CHILD_TIMEOUT_SECONDS = 300;
    private static final String TEST_PLATFORM = "TestPlatform7zjb";
    private static final String WARNING = "7-Zip-JBinding: WARNING: can't use '";

    private static final int CONCURRENT_ROUNDS = 15;
    private static final int CONCURRENT_JVMS = 12;

    private File tmpDir;
    private File finalDir;
    private List<String> libraryNames;
    private List<String> libraryHashes;

    /** Result of one child JVM. */
    private static class ChildResult {
        String stdout;
        String stderr;
        int exitValue;

        String directory() {
            for (String line : stdout.split("\\r?\\n")) {
                if (line.startsWith(CHILD_DIR)) {
                    return line.substring(CHILD_DIR.length());
                }
            }
            return null;
        }

        void assertOk() {
            assertEquals(this.toString(), 0, exitValue);
            assertTrue(this.toString(), stdout.contains(CHILD_OK));
        }

        void assertOkWithoutWarning() {
            assertOk();
            assertFalse(this.toString(), stderr.contains("WARNING"));
        }

        @Override
        public String toString() {
            return "child JVM exit value " + exitValue + ", stdout:\n" + stdout + "\nstderr:\n" + stderr;
        }
    }

    @Before
    public void createTempDirectory() throws Exception {
        tmpDir = Files.createTempDirectory("sevenzipjbinding-tmpdir-test-").toFile();
        String platform = SevenZip.getPlatformBestMatch();
        Properties properties = libProperties(platform);
        libraryNames = new ArrayList<String>();
        libraryHashes = new ArrayList<String>();
        for (int i = 1; properties.getProperty("lib." + i + ".name") != null; i++) {
            libraryNames.add(properties.getProperty("lib." + i + ".name"));
            libraryHashes.add(properties.getProperty("lib." + i + ".hash").trim().toLowerCase());
        }
        assertTrue(libraryNames.size() > 0);
        // Spelled out on purpose (not computed by the code under test)
        finalDir = new File(tmpDir,
                "SevenZipJBinding-" + System.getProperty("user.name") + "-" + properties.getProperty("build.ref"));
    }

    @After
    public void deleteTempDirectory() {
        if (tmpDir != null) {
            deleteRecursively(tmpDir);
        }
    }

    private static Properties libProperties(String platform) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = SevenZip.class.getResourceAsStream("/" + platform + "/sevenzipjbinding-lib.properties")) {
            properties.load(in);
        }
        return properties;
    }

    // ---- Scenarios ----

    @Test
    public void freshDirectoryIsCreatedComplete() throws Exception {
        ChildResult result = runChild("init");
        result.assertOkWithoutWarning();
        assertEquals(finalDir.getAbsolutePath(), result.directory());
        assertLibrariesValid(finalDir);
        assertOnlyFinalDirectoryLeft();
        assertMode700(finalDir);
    }

    @Test
    public void existingDirectoryIsReused() throws Exception {
        runChild("init").assertOkWithoutWarning();
        File library = new File(finalDir, libraryNames.get(0));
        Object fileKey = fileKey(library);
        long lastModified = library.lastModified();

        ChildResult result = runChild("init");
        result.assertOkWithoutWarning();
        assertEquals(finalDir.getAbsolutePath(), result.directory());
        assertEquals("library rewritten", fileKey, fileKey(library));
        assertEquals("library rewritten", lastModified, library.lastModified());
        assertOnlyFinalDirectoryLeft();
    }

    @Test
    public void damagedLibraryIsReplaced() throws Exception {
        runChild("init").assertOkWithoutWarning();
        File library = new File(finalDir, libraryNames.get(0));
        try (OutputStream out = new FileOutputStream(library)) {
            out.write(new byte[] { 1, 2, 3 });
        }
        assertReplacedByNextChild();
    }

    @Test
    public void missingLibraryIsReplaced() throws Exception {
        runChild("init").assertOkWithoutWarning();
        assertTrue(new File(finalDir, libraryNames.get(0)).delete());
        assertReplacedByNextChild();
    }

    @Test
    public void regularFileInPlaceOfTheDirectoryIsReplaced() throws Exception {
        assertTrue(finalDir.createNewFile());
        assertReplacedByNextChild();
    }

    @Test
    public void symbolicLinkInPlaceOfTheDirectoryIsReplaced() throws Exception {
        assumePosix();
        File elsewhere = new File(tmpDir, "elsewhere");
        runChild("init").assertOkWithoutWarning();
        assertTrue(finalDir.renameTo(elsewhere));
        Files.createSymbolicLink(finalDir.toPath(), elsewhere.toPath());

        ChildResult result = runChild("init");
        result.assertOkWithoutWarning();
        assertFalse("link followed", Files.isSymbolicLink(finalDir.toPath()));
        assertLibrariesValid(finalDir);
        assertLibrariesValid(elsewhere); // the link target is left alone
    }

    @Test
    public void ownDirectoryWritableByOthersIsReplaced() throws Exception {
        assumePosix();
        runChild("init").assertOkWithoutWarning();
        File planted = new File(finalDir, "planted");
        assertTrue(planted.createNewFile());
        Files.setPosixFilePermissions(finalDir.toPath(), PosixFilePermissions.fromString("rwxrwxrwx"));

        assertReplacedByNextChild();
        assertFalse(planted.exists());
        assertMode700(finalDir);
    }

    @Test
    public void ownDirectoryWritableByGroupIsReplaced() throws Exception {
        assumePosix();
        runChild("init").assertOkWithoutWarning();
        Files.setPosixFilePermissions(finalDir.toPath(), PosixFilePermissions.fromString("rwxrwx---"));

        assertReplacedByNextChild();
        assertMode700(finalDir);
    }

    /** Needs root (or CAP_CHOWN) to hand the directory to another user: skipped otherwise. */
    @Test
    public void directoryOfAnotherUserIsNotUsed() throws Exception {
        assumePosix();
        runChild("init").assertOkWithoutWarning();
        UserPrincipal nobody;
        try {
            nobody = finalDir.toPath().getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("nobody");
            Files.setOwner(finalDir.toPath(), nobody);
        } catch (IOException e) {
            assumeTrue("can't change the owner (not root): " + e, false);
            return;
        }

        ChildResult result = runChild("init");
        result.assertOk();
        assertTrue(result.toString(), result.stderr.contains(WARNING + finalDir.getAbsolutePath() + "' "));
        assertTrue(result.toString(), result.stderr.contains("owned by 'nobody'"));
        File privateDir = new File(result.directory());
        assertPrivateDirectory(privateDir);
        assertEquals("foreign directory changed", nobody, Files.getOwner(finalDir.toPath(), LinkOption.NOFOLLOW_LINKS));
        assertLibrariesValid(finalDir);
    }

    @Test
    public void failedRenameIsRetried() throws Exception {
        ChildResult result = runChild("init", "failRenames=1");
        result.assertOkWithoutWarning();
        assertEquals(finalDir.getAbsolutePath(), result.directory());
        assertLibrariesValid(finalDir);
        assertOnlyFinalDirectoryLeft();
    }

    @Test
    public void failedRenameTwiceIsRetried() throws Exception {
        ChildResult result = runChild("init", "failRenames=2");
        result.assertOkWithoutWarning();
        assertEquals(finalDir.getAbsolutePath(), result.directory());
        assertOnlyFinalDirectoryLeft();
    }

    @Test
    public void renameFailingEveryTimeFallsBackToAPrivateDirectory() throws Exception {
        ChildResult result = runChild("init", "failRenames=3");
        result.assertOk();
        assertTrue(result.toString(), result.stderr.contains(WARNING + finalDir.getAbsolutePath() + "' "));
        File privateDir = new File(result.directory());
        assertPrivateDirectory(privateDir);
        assertTrue(result.toString(), result.stderr.contains("Using a private copy in '" + privateDir + "'"));
        assertFalse(finalDir.exists());
        File[] entries = tmpDir.listFiles();
        assertEquals(Arrays.toString(entries), 1, entries.length);
    }

    @Test
    public void libraryNotMatchingItsHashIsReported() throws Exception {
        File classPathDir = new File(tmpDir, "cp");
        File platformDir = new File(classPathDir, TEST_PLATFORM);
        assertTrue(platformDir.mkdirs());
        copyResource("/" + SevenZip.getPlatformBestMatch() + "/" + libraryNames.get(0),
                new File(platformDir, libraryNames.get(0)));
        writeTestPlatformProperties(platformDir, libraryNames.get(0), "0123456789012345678901234567890123456789");
        File extractDir = new File(tmpDir, "extract");
        assertTrue(extractDir.mkdir());

        ChildResult result = runChild(extractDir, classPathDir, "expectFailure", TEST_PLATFORM,
                "has SHA-1 " + libraryHashes.get(0) + ", but 'sevenzipjbinding-lib.properties' lists 0123");
        result.assertOk();
        assertEquals("leftovers", 0, extractDir.listFiles().length);
    }

    @Test
    public void libraryThatCantBeWrittenIsReported() throws Exception {
        // A library name with a sub-directory: the sub-directory doesn't exist in the extraction directory, so the
        // copy fails on every OS, even as root
        File classPathDir = new File(tmpDir, "cp");
        File platformSubDir = new File(classPathDir, TEST_PLATFORM + "/sub");
        assertTrue(platformSubDir.mkdirs());
        copyResource("/" + SevenZip.getPlatformBestMatch() + "/" + libraryNames.get(0),
                new File(platformSubDir, libraryNames.get(0)));
        writeTestPlatformProperties(platformSubDir.getParentFile(), "sub/" + libraryNames.get(0),
                libraryHashes.get(0));
        File extractDir = new File(tmpDir, "extract");
        assertTrue(extractDir.mkdir());

        ChildResult result = runChild(extractDir, classPathDir, "expectFailure", TEST_PLATFORM,
                "can't copy native library out of a resource file to the temporary location");
        result.assertOk();
        assertEquals("leftovers", 0, extractDir.listFiles().length);
    }

    @Test
    public void severalJvmsAtTheSameTime() throws Exception {
        for (int round = 1; round <= CONCURRENT_ROUNDS; round++) {
            File roundDir = new File(tmpDir, "round-" + round);
            assertTrue(roundDir.mkdir());
            long startAt = System.currentTimeMillis() + 1500;
            List<Process> processes = new ArrayList<Process>();
            List<File> outputs = new ArrayList<File>();
            for (int i = 0; i < CONCURRENT_JVMS; i++) {
                File output = new File(tmpDir, "round-" + round + "-jvm-" + i + ".log");
                outputs.add(output);
                processes.add(new ProcessBuilder(childCommand(roundDir, null, "initAt", Long.toString(startAt)))
                        .redirectErrorStream(true).redirectOutput(output).start());
            }
            for (int i = 0; i < CONCURRENT_JVMS; i++) {
                Process process = processes.get(i);
                assertTrue("child JVM timed out", process.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                String output = new String(Files.readAllBytes(outputs.get(i).toPath()), Charset.defaultCharset());
                assertEquals("round " + round + ", JVM " + i + ":\n" + output, 0, process.exitValue());
                assertTrue("round " + round + ", JVM " + i + ":\n" + output, output.contains(CHILD_OK));
                assertFalse("round " + round + ", JVM " + i + ":\n" + output, output.contains("WARNING"));
            }
            File roundFinalDir = new File(roundDir, finalDir.getName());
            assertLibrariesValid(roundFinalDir);
            File[] entries = roundDir.listFiles();
            assertEquals("round " + round + ": " + Arrays.toString(entries), 1, entries.length);
        }
    }

    // ---- Helpers ----

    private void assertReplacedByNextChild() throws Exception {
        ChildResult result = runChild("init");
        result.assertOkWithoutWarning();
        assertEquals(finalDir.getAbsolutePath(), result.directory());
        assertLibrariesValid(finalDir);
        assertOnlyFinalDirectoryLeft();
    }

    private void assertPrivateDirectory(File privateDir) throws Exception {
        assertNotEquals(finalDir, privateDir);
        assertEquals(tmpDir, privateDir.getParentFile());
        assertTrue(privateDir.getName(), privateDir.getName().startsWith(finalDir.getName() + "-"));
        assertLibrariesValid(privateDir);
        assertMode700(privateDir);
    }

    private void assertOnlyFinalDirectoryLeft() {
        File[] entries = tmpDir.listFiles();
        assertEquals(Arrays.toString(entries), 1, entries.length);
        assertEquals(finalDir, entries[0]);
    }

    private void assertLibrariesValid(File directory) throws Exception {
        assertTrue(directory + " is a directory", Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS));
        for (int i = 0; i < libraryNames.size(); i++) {
            File library = new File(directory, libraryNames.get(i));
            assertTrue(library + " exists", library.isFile());
            assertEquals(library.toString(), libraryHashes.get(i), sha1(library));
        }
    }

    private static void assertMode700(File directory) throws IOException {
        if (Files.getFileAttributeView(directory.toPath(), PosixFileAttributeView.class) == null) {
            return;
        }
        assertEquals(directory.toString(), "rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.toPath())));
    }

    private void assumePosix() {
        assumeTrue("POSIX file system needed",
                Files.getFileAttributeView(tmpDir.toPath(), PosixFileAttributeView.class) != null);
    }

    private static Object fileKey(File file) throws IOException {
        Object key = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes.class).fileKey();
        return key == null ? file.getAbsolutePath() : key;
    }

    private static String sha1(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA1");
        digest.update(Files.readAllBytes(file.toPath()));
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) {
            result.append(String.format("%02x", 0xFF & b));
        }
        return result.toString();
    }

    private static void copyResource(String resource, File target) throws IOException {
        try (InputStream in = SevenZip.class.getResourceAsStream(resource)) {
            assertTrue(resource, in != null);
            Files.copy(in, target.toPath());
        }
    }

    private static void writeTestPlatformProperties(File platformDir, String libName, String hash)
            throws IOException {
        Properties properties = new Properties();
        properties.setProperty("lib.1.name", libName);
        properties.setProperty("lib.1.hash", hash);
        properties.setProperty("build.ref", "test-build-ref");
        try (OutputStream out = new FileOutputStream(new File(platformDir, "sevenzipjbinding-lib.properties"))) {
            properties.store(out, null);
        }
    }

    private ChildResult runChild(String... args) throws Exception {
        return runChild(tmpDir, null, args);
    }

    private ChildResult runChild(File extractDir, File extraClassPath, String... args) throws Exception {
        File stdout = File.createTempFile("child-stdout-", ".log");
        File stderr = File.createTempFile("child-stderr-", ".log");
        try {
            Process process = new ProcessBuilder(childCommand(extractDir, extraClassPath, args)).redirectOutput(stdout)
                    .redirectError(stderr).start();
            process.getOutputStream().close();
            assertTrue("child JVM timed out", process.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            ChildResult result = new ChildResult();
            result.exitValue = process.exitValue();
            result.stdout = new String(Files.readAllBytes(stdout.toPath()), Charset.defaultCharset());
            result.stderr = new String(Files.readAllBytes(stderr.toPath()), Charset.defaultCharset());
            return result;
        } finally {
            stdout.delete();
            stderr.delete();
        }
    }

    private static List<String> childCommand(File extractDir, File extraClassPath, String... args) {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String classPath = System.getProperty("java.class.path");
        if (extraClassPath != null) {
            classPath += File.pathSeparator + extraClassPath.getAbsolutePath();
        }
        List<String> command = new ArrayList<String>(
                Arrays.asList(java, "-Xmx64m", "-cp", classPath, Child.class.getName(), extractDir.getAbsolutePath()));
        command.addAll(Arrays.asList(args));
        return command;
    }

    private static void deleteRecursively(File file) {
        if (!Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }

    /**
     * Runs in the child JVM: <code>Child &lt;tmp-directory&gt; &lt;command&gt; ...</code>. Prints
     * {@value NativeLibraryTempDirectoryTest#CHILD_OK} and exits with 0 on success.
     * <ul>
     * <li><code>init [failRenames=N]</code>: initialize, print the directory of the libraries</li>
     * <li><code>initAt &lt;time-millis&gt;</code>: wait until the time, then initialize</li>
     * <li><code>expectFailure &lt;platform&gt; &lt;message-part&gt;</code>: initialization must fail</li>
     * </ul>
     */
    public static class Child {
        public static void main(String[] args) throws Exception {
            File tmpDir = new File(args[0]);
            String command = args[1];
            if (command.equals("expectFailure")) {
                expectFailure(tmpDir, args[2], args[3]);
            } else {
                if (command.equals("initAt")) {
                    long startAt = Long.parseLong(args[2]);
                    while (System.currentTimeMillis() < startAt) {
                        Thread.yield();
                    }
                } else if (args.length > 2 && args[2].startsWith("failRenames=")) {
                    Field field = Class.forName("net.sf.sevenzipjbinding.NativeLibraryExtractor")
                            .getDeclaredField("simulatedRenameFailures");
                    field.setAccessible(true);
                    field.setInt(null, Integer.parseInt(args[2].substring("failRenames=".length())));
                }
                SevenZip.initSevenZipFromPlatformJAR(tmpDir);
                if (!SevenZip.isInitializedSuccessfully()) {
                    fail("not initialized");
                }
                SevenZip.getSevenZipVersion();
                File[] artifacts = SevenZip.getTemporaryArtifacts();
                System.out.println(CHILD_DIR + artifacts[artifacts.length - 1].getAbsolutePath());
            }
            System.out.println(CHILD_OK);
            System.exit(0);
        }

        private static void expectFailure(File tmpDir, String platform, String messagePart) {
            try {
                SevenZip.initSevenZipFromPlatformJAR(platform, tmpDir);
                fail("initialization succeeded");
            } catch (SevenZipNativeInitializationException e) {
                if (!String.valueOf(e.getMessage()).contains(messagePart)) {
                    fail("unexpected message: " + e.getMessage());
                }
                if (SevenZip.getLastInitializationException() != e) {
                    fail("exception not recorded as the last initialization exception");
                }
                if (SevenZip.isInitializedSuccessfully()) {
                    fail("reported as initialized");
                }
            }
        }

        private static void fail(String message) {
            System.out.println("FAILED: " + message);
            System.exit(1);
        }
    }
}
