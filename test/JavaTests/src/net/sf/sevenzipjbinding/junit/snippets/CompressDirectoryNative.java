package net.sf.sevenzipjbinding.junit.snippets;

/* BEGIN_SNIPPET(CompressDirectoryNative) */
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutFeatureSetLevel;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.NativeFileInStream;
import net.sf.sevenzipjbinding.impl.NativeFileOutStream;
import net.sf.sevenzipjbinding.impl.OutItemFactory;

/**
 * Pack a directory tree from disk into an archive, letting the native 7-Zip engine read every file itself.
 *
 * <p>This is the compression counterpart of {@code ExtractToFolderNative}: the common "zip up these
 * files" task, where the data comes straight from file paths. Each input file is handed to the engine as
 * a {@link NativeFileInStream} and the archive is written through a {@link NativeFileOutStream}, so the
 * whole operation reads and writes files in C++ - no JNI call per block, and not a single {@code byte[]}
 * buffer in the Java heap for the file data. On a large tree that removes the per-chunk allocation and
 * the garbage collection behind it; the memory this program uses does not grow with the data.
 *
 * <p><b>Structure.</b> Like the extraction examples it runs in phases:
 * <ol>
 *   <li><b>Plan</b> - walk the tree once and snapshot every regular file: its path inside the archive and
 *       its size. Symbolic links and special files are skipped (a link's target, not its bytes, is what a
 *       naive copy would store), and the output archive is skipped if it lives inside the tree.</li>
 *   <li><b>Create</b> - one {@code createArchive()} call. For each item the engine asks for its metadata
 *       ({@code getItemInformation}) and then its bytes ({@code getStream}); we answer with a native file
 *       stream and never touch the data ourselves.</li>
 *   <li><b>Account</b> - print what went in and return an exit code a script can trust.</li>
 * </ol>
 *
 * <p><b>The size contract.</b> The engine must know each item's size before it reads it, so the size is
 * snapshotted in the plan phase with {@link File#length()}. If a file is modified between the plan and the
 * moment the engine reads it, the bytes delivered will not match the declared size and the engine fails
 * the operation - the honest outcome for a file that changed under us. Snapshot, then archive a quiet tree.
 *
 * <p><b>Failures.</b> A file that cannot be opened when the engine reaches it (deleted, permission denied)
 * makes the native read fail; 7-Zip-JBinding raises a {@link SevenZipException} naming the path, which
 * {@code createArchive()} throws. The same goes for the output: if the archive file cannot be created or
 * written (full disk), that surfaces as a {@code SevenZipException} too. Both are caught in one place.
 *
 * <p>Empty directories are not stored as separate entries here - parent directories are recreated from the
 * file paths on extraction. Storing empty directories explicitly (an extra item with
 * {@code setPropertyIsDir(true)}) is a small, deliberate addition when an application needs it.
 */
public class CompressDirectoryNative {

    /** The archive format to write. Change this one line to produce zip, tar, ... instead. */
    private static final ArchiveFormat FORMAT = ArchiveFormat.SEVEN_ZIP;

    // =============================================================================================
    // Plan: one regular file, snapshotted
    // =============================================================================================

    /** A single file approved for archiving, with the values the engine will ask for. */
    static final class Entry {
        final File file;         // the source file on disk
        final String archivePath; // its path inside the archive, always '/'-separated
        final long size;          // snapshot of file.length() taken during planning
        final long lastModified;

        Entry(File file, String archivePath, long size, long lastModified) {
            this.file = file;
            this.archivePath = archivePath;
            this.size = size;
            this.lastModified = lastModified;
        }
    }

    private final List<Entry> entries = new ArrayList<Entry>();
    private final List<String> planProblems = new ArrayList<String>();
    private final File root;          // canonical root of the tree being archived
    private final File archiveFile;   // canonical output file, so we never archive it into itself

    CompressDirectoryNative(File root, File archiveFile) throws IOException {
        this.root = root.getCanonicalFile();
        this.archiveFile = archiveFile.getCanonicalFile();
    }

    /** Walk the tree once; collect regular files in a stable (sorted) order. Never follows links. */
    private void plan() throws IOException {
        if (!root.isDirectory()) {
            throw new IOException("Not a directory: " + root);
        }
        collect(root, "");
        Collections.sort(entries, (a, b) -> a.archivePath.compareTo(b.archivePath));
    }

    private void collect(File dir, String prefix) {
        File[] children = dir.listFiles();
        if (children == null) {
            planProblems.add("cannot list directory: " + relative(dir));
            return;
        }
        for (File child : children) {
            String archivePath = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            // Never follow symbolic links: archiving the link's target bytes would be a surprise, and a
            // link to a directory could walk us out of the tree or into a cycle.
            if (Files.isSymbolicLink(child.toPath())) {
                planProblems.add("skipped symbolic link: " + archivePath);
                continue;
            }
            if (child.isDirectory()) {
                collect(child, archivePath); // parent dirs are implied by the file paths they contain
            } else if (child.isFile()) {
                if (isSameFile(child, archiveFile)) {
                    continue; // never pack the output archive into itself
                }
                entries.add(new Entry(child, archivePath, child.length(), child.lastModified()));
            } else {
                planProblems.add("skipped special file: " + archivePath);
            }
        }
    }

    private static boolean isSameFile(File a, File b) {
        try {
            return a.getCanonicalFile().equals(b);
        } catch (IOException e) {
            return false;
        }
    }

    private String relative(File file) {
        try {
            String path = file.getCanonicalPath();
            String rootPath = root.getPath();
            return path.startsWith(rootPath) ? path.substring(rootPath.length()).replace('\\', '/') : path;
        } catch (IOException e) {
            return file.getPath();
        }
    }

    // =============================================================================================
    // Create: one createArchive() call; answer with native file streams, touch no bytes
    // =============================================================================================

    private final class CreateCallback implements IOutCreateCallback<IOutItemAllFormats> {
        private int currentIndex = -1;

        public IOutItemAllFormats getItemInformation(int index, OutItemFactory<IOutItemAllFormats> factory)
                throws SevenZipException {
            Entry entry = entries.get(index);
            IOutItemAllFormats item = factory.createOutItem();
            item.setPropertyPath(entry.archivePath);
            item.setDataSize(entry.size); // must be known up front - snapshotted in the plan phase
            item.setPropertyLastModificationTime(new Date(entry.lastModified));
            return item;
        }

        public ISequentialInStream getStream(int index) throws SevenZipException {
            currentIndex = index;
            // Read this file straight from disk in the native layer: no JNI per block, no byte[] copy.
            return new NativeFileInStream(entries.get(index).file);
        }

        public void setOperationResult(boolean operationResultOk) {
            // Per-item result. A false here means the engine rejected the item we just streamed.
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }

        /** The item the engine was last reading - used to name a file in an error message. */
        int currentIndex() {
            return currentIndex;
        }
    }

    /** Plan, create, and account. @return true if the archive was written cleanly. */
    boolean compress() {
        try {
            plan();
        } catch (IOException e) {
            System.err.println("Cannot plan the archive: " + e.getMessage());
            return false;
        }

        CreateCallback callback = new CreateCallback();
        boolean created = false;
        IOutCreateArchive<IOutItemAllFormats> outArchive = null;
        try {
            outArchive = SevenZip.openOutArchive(FORMAT);
            if (outArchive instanceof IOutFeatureSetLevel) {
                ((IOutFeatureSetLevel) outArchive).setLevel(5);
            }
            // The archive file and every input file are opened, read and written by the engine in C++.
            outArchive.createArchive(new NativeFileOutStream(archiveFile), entries.size(), callback);
            created = true;
        } catch (SevenZipException e) {
            int index = callback.currentIndex();
            String where = index >= 0 && index < entries.size() ? " (while reading " + entries.get(index).archivePath + ")" : "";
            System.err.println("Cannot create the archive" + where + ": " + e.getMessage());
            e.printStackTraceExtended();
        } finally {
            if (outArchive != null) {
                try {
                    outArchive.close(); // flushes and finalizes; a close failure invalidates the archive
                } catch (IOException e) {
                    System.err.println("Cannot finalize the archive: " + e.getMessage());
                    created = false;
                }
            }
        }

        if (!created) {
            archiveFile.delete(); // never leave a half-written archive behind
            return false;
        }
        report();
        return planProblems.isEmpty();
    }

    private void report() {
        System.out.println("     Size | Path");
        System.out.println("----------+--------------------------");
        long total = 0;
        for (Entry entry : entries) {
            System.out.println(String.format("%9d | %s", entry.size, entry.archivePath));
            total += entry.size;
        }
        System.out.println("----------+--------------------------");
        System.out.println(String.format("%9d | %d file%s", total, entries.size(), entries.size() == 1 ? "" : "s"));
        for (String problem : planProblems) {
            System.err.println("  " + problem);
        }
    }

    // =============================================================================================
    // Command line
    // =============================================================================================

    /** @return the process exit code: 0 = archive written, everything included; 1 = problem. */
    public static int run(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java CompressDirectoryNative <source-directory> <archive>");
            return 1;
        }
        try {
            CompressDirectoryNative compressor = new CompressDirectoryNative(new File(args[0]), new File(args[1]));
            return compressor.compress() ? 0 : 1;
        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }
}
/* END_SNIPPET */
