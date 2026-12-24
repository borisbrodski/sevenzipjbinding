package consumerapp.smoke;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive7z;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.util.ByteArrayStream;
import net.sf.sevenzipjbinding.util.ItemType;

/**
 * Uses 7-Zip-JBinding the way an application does, in a release build shrunk and obfuscated by R8: creates a 7z
 * archive in memory (several compression threads, an encrypted one too), opens and extracts it with callbacks
 * implemented here, and provokes an error. The result goes to logcat with the tag {@link #TAG}:
 * <code>RESULT &lt;token&gt; OK ...</code> or <code>RESULT &lt;token&gt; FAILED ...</code>. See <code>run.sh</code>.
 */
public class SmokeActivity extends Activity {
    static final String TAG = "7zjb-consumer";
    private static final String PASSWORD = "geheim-ä中";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // run.sh passes a token per start, to tell the result of this start from older ones in the log
        final String token = getIntent().getStringExtra("token");
        new Thread(new Runnable() {
            public void run() {
                try {
                    Log.i(TAG, "RESULT " + token + " OK " + test());
                } catch (Throwable t) {
                    Log.e(TAG, "RESULT " + token + " FAILED " + t, t);
                }
                finish();
            }
        }, "7zjb-consumer-test").start();
    }

    private static String test() throws Exception {
        // No initialization call: the first use loads lib7-Zip-JBinding.so of the APK.
        byte[][] contents = new byte[3][];
        Random random = new Random(42);
        for (int i = 0; i < contents.length; i++) {
            // 1.5 MB each, half compressible: enough for 7-Zip's LZMA2 encoder to use its worker threads
            contents[i] = new byte[1500000];
            random.nextBytes(contents[i]);
            Arrays.fill(contents[i], 0, contents[i].length / 2, (byte) ('a' + i));
        }

        roundTrip(contents, null);
        roundTrip(contents, PASSWORD);

        try {
            SevenZip.openInArchive(ArchiveFormat.ZIP, new ByteArrayStream("no archive".getBytes("UTF-8"), false));
            throw new AssertionError("Opened a text as a zip archive");
        } catch (SevenZipException e) {
            if (!String.valueOf(e.getMessage()).contains("Archive file (format: zip) can't be opened")) {
                throw new AssertionError("Unexpected message: " + e.getMessage());
            }
        }

        return "version=" + SevenZip.getSevenZipJBindingVersion() + " 7-Zip=" + SevenZip.getSevenZipVersion().version
                + " platform=" + SevenZip.getUsedPlatform() + " api=" + Build.VERSION.SDK_INT + " arch="
                + System.getProperty("os.arch") + " process="
                + new java.io.File("/proc/self/exe").getCanonicalFile().getName() + " pagesize="
                + Os.sysconf(OsConstants._SC_PAGESIZE);
    }

    private static void roundTrip(final byte[][] contents, final String password) throws Exception {
        ByteArrayStream archive = new ByteArrayStream(16 * 1024 * 1024);
        IOutCreateArchive7z outArchive = SevenZip.openOutArchive7z();
        try {
            outArchive.setLevel(5);
            outArchive.setThreadCount(4);
            if (password != null) {
                outArchive.setHeaderEncryption(true);
            }
            outArchive.createArchive(archive, contents.length,
                    password == null ? new CreateCallback(contents) : new EncryptingCreateCallback(contents, password));
        } finally {
            outArchive.close();
        }

        archive.rewind();
        IInArchive inArchive = password == null ? SevenZip.openInArchive(null, archive)
                : SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, archive, password);
        try {
            if (inArchive.getArchiveFormat() != ArchiveFormat.SEVEN_ZIP || inArchive.getNumberOfItems() != contents.length) {
                throw new AssertionError(inArchive.getArchiveFormat() + " with " + inArchive.getNumberOfItems() + " items");
            }
            for (int i = 0; i < contents.length; i++) {
                if (!("file" + i + ".bin").equals(inArchive.getProperty(i, PropID.PATH))
                        || ItemType.of(inArchive, i) != ItemType.REGULAR_FILE) {
                    throw new AssertionError("Item " + i + ": " + inArchive.getProperty(i, PropID.PATH));
                }
            }
            ExtractCallback extractCallback = password == null ? new ExtractCallback(contents.length)
                    : new DecryptingExtractCallback(contents.length, password);
            inArchive.extract(null, false, extractCallback);
            for (int i = 0; i < contents.length; i++) {
                if (extractCallback.results[i] != ExtractOperationResult.OK
                        || !Arrays.equals(contents[i], extractCallback.extracted[i].toByteArray())) {
                    throw new AssertionError("Item " + i + " (password: " + (password != null) + "): "
                            + extractCallback.results[i]);
                }
            }
        } finally {
            inArchive.close();
        }
    }

    private static class CreateCallback implements IOutCreateCallback<IOutItem7z> {
        private final byte[][] contents;

        CreateCallback(byte[][] contents) {
            this.contents = contents;
        }

        public void setOperationResult(boolean operationResultOk) {
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }

        public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory) {
            IOutItem7z item = outItemFactory.createOutItem();
            item.setDataSize(Long.valueOf(contents[index].length));
            item.setPropertyPath("file" + index + ".bin");
            return item;
        }

        public ISequentialInStream getStream(int index) {
            return new ByteArrayStream(contents[index], false);
        }
    }

    private static class EncryptingCreateCallback extends CreateCallback implements ICryptoGetTextPassword {
        private final String password;

        EncryptingCreateCallback(byte[][] contents, String password) {
            super(contents);
            this.password = password;
        }

        public String cryptoGetTextPassword() {
            return password;
        }
    }

    private static class ExtractCallback implements IArchiveExtractCallback {
        final ByteArrayOutputStream[] extracted;
        final ExtractOperationResult[] results;
        private int current;

        ExtractCallback(int items) {
            extracted = new ByteArrayOutputStream[items];
            results = new ExtractOperationResult[items];
        }

        public ISequentialOutStream getStream(int index, ExtractAskMode extractAskMode) {
            current = index;
            if (extractAskMode != ExtractAskMode.EXTRACT) {
                return null;
            }
            final ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            extracted[index] = outputStream;
            return new ISequentialOutStream() {
                public int write(byte[] data) {
                    outputStream.write(data, 0, data.length);
                    return data.length;
                }
            };
        }

        public void prepareOperation(ExtractAskMode extractAskMode) {
        }

        public void setOperationResult(ExtractOperationResult extractOperationResult) {
            results[current] = extractOperationResult;
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }
    }

    private static class DecryptingExtractCallback extends ExtractCallback implements ICryptoGetTextPassword {
        private final String password;

        DecryptingExtractCallback(int items, String password) {
            super(items);
            this.password = password;
        }

        public String cryptoGetTextPassword() {
            return password;
        }
    }
}
