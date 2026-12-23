package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.BeforeClass;
import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive7z;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.tools.AndroidTools;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Several threads reading the first properties after the initialization at the same moment, each on its own archive.
 * <p>
 * The classes for the property values (<code>Long</code>, <code>Date</code>, ...) were resolved lazily by the first
 * conversion, without synchronization: threads converting at the same moment stored their local class references in
 * the shared globals and passed each other's local references to <code>NewGlobalRef()</code>. Checked JNI aborts with
 * "Bad global or local ref passed to JNI" in <code>nativeGetProperty</code>, without checks it is undefined (crashes
 * were reported). Reported with 6 threads reading properties while another closes the archive; the close doesn't
 * matter.
 * <p>
 * The window exists once per JVM, so each round is a fresh child JVM with <code>-Xcheck:jni</code> (about 3 of 4
 * rounds abort with the old code).
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class ConcurrentFirstPropertyReadTest {
    private static final int ROUNDS = 10;
    private static final int THREADS = 16;
    private static final int ITEMS = 20;
    private static final String CHILD_OK = "CHILD-OK";
    private static final long CHILD_TIMEOUT_SECONDS = 300;

    @BeforeClass
    public static void notOnAndroid() {
        AndroidTools.assumeNotAndroid("starts child JVMs");
    }

    @Test
    public void threadsReadingTheFirstPropertiesAtOnce() throws Exception {
        if (!SevenZip.isInitializedSuccessfully()) {
            SevenZip.initSevenZipFromPlatformJAR();
        }
        // Created here: creating it in the child would convert properties before the threads start
        File archive = File.createTempFile("sevenzipjbinding-first-read-", ".7z");
        try {
            Files.write(archive.toPath(), create());
            for (int round = 1; round <= ROUNDS; round++) {
                runChild(archive, round);
            }
        } finally {
            archive.delete();
        }
    }

    private static byte[] create() throws Exception {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        IOutCreateArchive7z outArchive = SevenZip.openOutArchive7z();
        try {
            outArchive.createArchive(outStream, ITEMS, new IOutCreateCallback<IOutItem7z>() {
                public void setOperationResult(boolean operationResultOk) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }

                public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory) {
                    IOutItem7z item = outItemFactory.createOutItem();
                    item.setDataSize(Long.valueOf(content(index).length));
                    item.setPropertyPath("item-" + index + ".txt");
                    item.setPropertyLastModificationTime(new Date(1000000000000L + index * 1000L));
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return new ByteArrayStream(content(index), false);
                }
            });
        } finally {
            outArchive.close();
        }
        return outStream.getBytes();
    }

    private static byte[] content(int index) {
        return ("content of item " + index).getBytes();
    }

    private static void runChild(File archive, int round) throws Exception {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        List<String> command = Arrays.asList(java, "-Xcheck:jni", "-Xmx128m", "-cp",
                System.getProperty("java.class.path"), Child.class.getName(), archive.getAbsolutePath());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        String output = readAll(process.getInputStream());
        assertTrue("child JVM timed out", process.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        String message = "round " + round + ", child JVM exit value " + process.exitValue() + ":\n" + output;
        assertTrue(message, !output.contains("FATAL ERROR") && !output.contains("Bad global or local ref"));
        assertEquals(message, 0, process.exitValue());
        assertTrue(message, output.contains(CHILD_OK));
    }

    private static String readAll(InputStream inputStream) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            result.write(buffer, 0, read);
        }
        return new String(result.toByteArray());
    }

    /**
     * Runs in the child JVM: {@code Child <archive>}. Opens one archive per thread (no property conversion yet), then
     * releases all threads at once to read properties. Prints {@value ConcurrentFirstPropertyReadTest#CHILD_OK} and
     * exits with 0 on success.
     */
    public static class Child {
        public static void main(String[] args) throws Exception {
            SevenZip.initSevenZipFromPlatformJAR();
            byte[] bytes = Files.readAllBytes(new File(args[0]).toPath());
            final IInArchive[] archives = new IInArchive[THREADS];
            for (int i = 0; i < THREADS; i++) {
                archives[i] = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, new ByteArrayStream(bytes, false));
            }
            final CyclicBarrier barrier = new CyclicBarrier(THREADS);
            final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
            List<Thread> threads = new ArrayList<Thread>();
            for (int i = 0; i < THREADS; i++) {
                final IInArchive archive = archives[i];
                Thread thread = new Thread() {
                    @Override
                    public void run() {
                        try {
                            barrier.await();
                            for (int index = 0; index < ITEMS; index++) {
                                check(archive, index);
                            }
                        } catch (Throwable e) {
                            failure.compareAndSet(null, e);
                        }
                    }
                };
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            for (IInArchive archive : archives) {
                archive.close();
            }
            if (failure.get() != null) {
                failure.get().printStackTrace();
                System.exit(1);
            }
            System.out.println(CHILD_OK);
            System.exit(0);
        }

        private static void check(IInArchive archive, int index) throws SevenZipException {
            // 7-Zip may store the items in another order: the path tells which one it is
            Object size = archive.getProperty(index, PropID.SIZE);
            Object time = archive.getProperty(index, PropID.LAST_MODIFICATION_TIME);
            Object path = archive.getProperty(index, PropID.PATH);
            Object isFolder = archive.getProperty(index, PropID.IS_FOLDER);
            if (!(path instanceof String) || !((String) path).matches("item-[0-9]+\\.txt")) {
                throw new AssertionError("item " + index + ": path " + path);
            }
            int created = Integer.parseInt(((String) path).replaceAll("[^0-9]", ""));
            if (!Long.valueOf(content(created).length).equals(size)) {
                throw new AssertionError(path + ": size " + size);
            }
            if (!new Date(1000000000000L + created * 1000L).equals(time)) {
                throw new AssertionError(path + ": time " + time);
            }
            if (!Boolean.FALSE.equals(isFolder)) {
                throw new AssertionError(path + ": is folder " + isFolder);
            }
        }
    }
}
