package net.sf.sevenzipjbinding.junit.initialization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive7z;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Simulates the race between JVMs that start at the same moment and initialize 7-Zip-JBinding the default way
 * ({@link SevenZip#initSevenZipFromPlatformJAR()}, temporary directory from <code>java.io.tmpdir</code>), as several
 * instances of an application or parallel build/test processes do. Every child JVM then compresses and extracts a 7z
 * archive with two threads, so a library rewritten under a running JVM shows up as a crash.
 * <p>
 * Each round starts {@value #JVMS} JVMs at once on a fresh directory, then the same number on the directory the first
 * group created (reuse while others load). Before the fix about 2 % of the starts on a fresh directory crashed (SIGSEGV
 * in the dynamic loader) or failed ("Directory ... couldn't be created"). More rounds:
 * <code>-Dsevenziptest.multi_jvm_rounds=N</code>.
 * <p>
 * Own ctest bundle (<code>JUnit-init-multi-jvm</code>): it starts hundreds of JVMs.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class MultiJvmInitializationTest {
    private static final String CHILD_OK = "CHILD-OK";
    private static final int JVMS = 12;
    private static final int DEFAULT_ROUNDS = 20;
    private static final long CHILD_TIMEOUT_SECONDS = 300;

    private File tmpDir;
    private int starts;

    @Before
    public void createTempDirectory() throws Exception {
        tmpDir = Files.createTempDirectory("sevenzipjbinding-multi-jvm-").toFile();
    }

    @After
    public void deleteTempDirectory() {
        if (tmpDir != null) {
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void severalJvmsInitializingAtTheSameMoment() throws Exception {
        int rounds = Integer.getInteger("sevenziptest.multi_jvm_rounds", DEFAULT_ROUNDS).intValue();
        for (int round = 1; round <= rounds; round++) {
            File roundDir = new File(tmpDir, "round-" + round);
            assertTrue(roundDir.mkdir());
            startAtOnce(roundDir, "round " + round + " (fresh directory)");
            File[] afterFresh = roundDir.listFiles();
            assertEquals("round " + round + ": " + Arrays.toString(afterFresh), 1, afterFresh.length);
            Object fileKey = Files.readAttributes(afterFresh[0].toPath(),
                    java.nio.file.attribute.BasicFileAttributes.class).fileKey();

            startAtOnce(roundDir, "round " + round + " (existing directory)");
            File[] afterReuse = roundDir.listFiles();
            assertEquals("round " + round + ": " + Arrays.toString(afterReuse), 1, afterReuse.length);
            assertEquals("directory replaced although valid", fileKey, Files.readAttributes(afterReuse[0].toPath(),
                    java.nio.file.attribute.BasicFileAttributes.class).fileKey());
        }
    }

    private void startAtOnce(File javaTmpDir, String what) throws Exception {
        int start = ++starts;
        long startAt = System.currentTimeMillis() + 1500;
        List<Process> processes = new ArrayList<Process>();
        List<File> outputs = new ArrayList<File>();
        for (int i = 0; i < JVMS; i++) {
            // Own names per start: on Windows a child can inherit the handles of the logs of the other children
            // started at the same moment, so a log can't be deleted before all of them have ended (@After does it)
            File output = new File(tmpDir, "start-" + start + "-jvm-" + i + ".log");
            outputs.add(output);
            String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
            List<String> command = Arrays.asList(java, "-Xmx64m", "-Djava.io.tmpdir=" + javaTmpDir.getAbsolutePath(),
                    "-cp", System.getProperty("java.class.path"), Child.class.getName(), Long.toString(startAt));
            processes.add(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start());
        }
        for (int i = 0; i < JVMS; i++) {
            Process process = processes.get(i);
            assertTrue(what + ", JVM " + i + " timed out", process.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            String output = new String(Files.readAllBytes(outputs.get(i).toPath()), Charset.defaultCharset());
            String message = what + ", JVM " + i + ", exit value " + process.exitValue() + ":\n" + output;
            assertEquals(message, 0, process.exitValue());
            assertTrue(message, output.contains(CHILD_OK));
            assertFalse(message, output.contains("WARNING"));
        }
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
     * Runs in the child JVM: <code>Child &lt;start-time-millis&gt;</code>. Waits for the start time, initializes the
     * default way, compresses and extracts 1 MB with two threads, prints {@value MultiJvmInitializationTest#CHILD_OK}.
     */
    public static class Child {
        public static void main(String[] args) throws Exception {
            long startAt = Long.parseLong(args[0]);
            while (System.currentTimeMillis() < startAt) {
                Thread.yield();
            }
            SevenZip.initSevenZipFromPlatformJAR();

            final byte[] data = new byte[1024 * 1024];
            Random random = new Random(1);
            for (int i = 0; i < data.length; i++) {
                data[i] = (byte) ('a' + random.nextInt(16));
            }
            ByteArrayStream archive = new ByteArrayStream(Integer.MAX_VALUE);
            IOutCreateArchive7z outArchive = SevenZip.openOutArchive7z();
            outArchive.setThreadCount(2);
            outArchive.createArchive(archive, 1, new IOutCreateCallback<IOutItem7z>() {
                public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory) {
                    IOutItem7z item = outItemFactory.createOutItem();
                    item.setPropertyPath("data.bin");
                    item.setDataSize((long) data.length);
                    item.setPropertyLastModificationTime(new Date());
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return new ByteArrayStream(data, false);
                }

                public void setOperationResult(boolean operationResultOk) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }
            });
            outArchive.close();

            archive.rewind();
            IInArchive inArchive = SevenZip.openInArchive(null, archive);
            ByteArrayStream extracted = new ByteArrayStream(Integer.MAX_VALUE);
            ExtractOperationResult result = inArchive.extractSlow(0, extracted);
            inArchive.close();
            if (result != ExtractOperationResult.OK
                    || !Arrays.equals(data, Arrays.copyOf(extracted.getBytes(), extracted.getSize()))) {
                System.out.println("FAILED: extraction " + result);
                System.exit(1);
            }
            System.out.println(CHILD_OK);
            System.exit(0);
        }
    }
}
