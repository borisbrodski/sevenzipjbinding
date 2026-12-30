package net.sf.sevenzipjbinding.junit.snippets;

/* BEGIN_SNIPPET(ExtractToFolderNative) */
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.ReportExtractResultIndexType;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.NativeFileInStream;
import net.sf.sevenzipjbinding.impl.NativeFileOutStream;
import net.sf.sevenzipjbinding.util.ItemType;

/**
 * Extract a whole archive into a directory, letting the native 7-Zip engine write every file itself.
 *
 * <p>This is the recommended way to unpack an archive to disk. It is the twin of {@code ExtractToFolder}
 * and keeps all of its rules - one {@code extract()} call so solid archives stay O(n), a strict
 * <em>plan&nbsp;&rarr;&nbsp;stream&nbsp;&rarr;&nbsp;account</em> structure, and the same path-traversal,
 * link and reserved-name safety - but it hands each output file to the engine as a
 * {@link NativeFileOutStream} instead of copying the bytes through a Java {@code OutputStream}.
 *
 * <p><b>Why native file streams here.</b> Extracting to disk is the one case where the data is going
 * straight to a file path, so there is nothing for Java to add in the middle. A {@link NativeFileOutStream}
 * lets the bundled engine open, write and close the file in C++:
 * <ul>
 *   <li><b>No JNI hop and no {@code byte[]} per chunk.</b> A plain {@code ISequentialOutStream} is called
 *       back for every ~128&nbsp;KiB block, each call crossing into the JVM with a fresh array; a native
 *       file stream removes both, which also removes the garbage-collection pressure behind it.</li>
 *   <li><b>The hot path is gone, not just short.</b> There is no {@code write()} loop to get right.</li>
 *   <li><b>Large files and all platforms</b> are the engine's own file code, the same that the 7-Zip
 *       command line uses.</li>
 * </ul>
 *
 * <p><b>The one rule the native model imposes.</b> While an item is being extracted, the <em>engine</em>
 * owns the file handle - your code never sees it. So anything that touches the finished file on disk
 * (setting its timestamp, deleting a half-written file after a failure) must happen <em>after</em>
 * {@code extract()} returns and every handle is closed, not from inside the callback. That is exactly
 * how this example is built: the callback only records what happened; a final pass does the filesystem
 * work. On Windows this is not optional - an open file cannot be deleted or have its time changed.
 *
 * <p><b>Failures</b> arrive on the same three channels as in {@code ExtractToFolder}: a non-OK
 * {@link ExtractOperationResult} per item (a CRC/data error, or encrypted data with no password - no
 * exception, {@code extract()} continues), a result that belongs to no single item in
 * {@code reportExtractResult()}, and - because the write now happens in the engine - an output error
 * such as a full disk surfaces as the {@link SevenZipException} thrown by {@code extract()} rather than
 * from a Java {@code write()}. All three are collected into one {@link Report}.
 */
public class ExtractToFolderNative {

    // =============================================================================================
    // Result types
    // =============================================================================================

    /** One item that could not be extracted as intended. Never fatal: the other items still extract. */
    public static final class ItemError {
        public final int index;
        public final String path;     // the item's path as stored in the archive
        public final String kind;     // what went wrong, in plain words
        public final Throwable cause; // null when the engine reported a result without an exception

        ItemError(int index, String path, String kind, Throwable cause) {
            this.index = index;
            this.path = path;
            this.kind = kind;
            this.cause = cause;
        }

        @Override
        public String toString() {
            return "[#" + index + " " + path + "] " + kind + (cause != null ? ": " + cause.getMessage() : "");
        }
    }

    /** Everything a caller needs to decide what to do next. */
    public static final class Report {
        public final List<ItemError> itemErrors;
        public final int filesPlanned;      // files the plan phase approved for extraction
        public final int filesExtracted;    // files written completely and verified OK by the engine
        public final int filesNotExtracted; // approved files that never reached an OK verdict
        public final SevenZipException archiveError; // extract() failed for a reason we did not cause

        Report(List<ItemError> itemErrors, int filesPlanned, int filesExtracted, int filesNotExtracted,
                SevenZipException archiveError) {
            this.itemErrors = Collections.unmodifiableList(itemErrors);
            this.filesPlanned = filesPlanned;
            this.filesExtracted = filesExtracted;
            this.filesNotExtracted = filesNotExtracted;
            this.archiveError = archiveError;
        }

        public boolean isClean() {
            return itemErrors.isEmpty() && archiveError == null && filesNotExtracted == 0;
        }
    }

    // =============================================================================================
    // The extractor: plan -> stream -> account
    // =============================================================================================

    public static class Extractor implements IArchiveExtractCallback {
        private static final boolean WINDOWS = File.separatorChar == '\\';

        private final IInArchive archive;
        private final File outputDir;      // canonical, absolute, exists, is a directory
        private final String fallbackName; // name for entries the archive does not name (see below)

        // plan
        private final Map<Integer, File> targets = new LinkedHashMap<Integer, File>();
        private final Map<Integer, String> displayNames = new LinkedHashMap<Integer, String>();
        private final List<ItemError> itemErrors = new ArrayList<ItemError>();
        private int filesPlanned;

        // stream: the callback only records outcomes here; it never touches the filesystem.
        private int currentIndex;
        private File currentFile;      // the file the engine is currently writing, or null if skipped
        private boolean currentRecorded;
        private final Map<Integer, File> extracted = new LinkedHashMap<Integer, File>(); // OK, ascending
        private final List<File> toDiscard = new ArrayList<File>();                       // partials to delete

        /**
         * @param archive     an open archive
         * @param archiveName the archive's file name; only used to name entries that carry no name
         * @param outputDir   where to extract to; created if missing
         * @throws IOException if the output directory cannot be created or resolved
         */
        public Extractor(IInArchive archive, String archiveName, File outputDir) throws IOException {
            this.archive = archive;
            // Resolve the output directory ONCE, up front. Every later safety check compares against this
            // canonical form, so relative paths ("", ".", "out") and symlinked directories all behave.
            File dir = outputDir.getAbsoluteFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("Output directory cannot be created: " + dir);
            }
            this.outputDir = dir.getCanonicalFile();
            this.fallbackName = fallbackName(archiveName);
        }

        // -------------------------------------------------------------------------------------
        // Phase 1: plan. Decide for every item what it is and where it may go - nothing is written.
        // -------------------------------------------------------------------------------------

        private void plan() {
            int count;
            try {
                count = archive.getNumberOfItems();
            } catch (SevenZipException e) {
                itemErrors.add(new ItemError(-1, "", "cannot read the item count", e));
                return;
            }
            for (int i = 0; i < count; i++) {
                try {
                    planItem(i);
                } catch (Exception e) {
                    // A damaged archive can make even a property lookup fail; that is one bad item,
                    // not a reason to abandon the rest.
                    itemErrors.add(new ItemError(i, "#" + i, "cannot read item properties", e));
                }
            }
        }

        private void planItem(int index) throws SevenZipException, IOException {
            String path = stringProperty(index, PropID.PATH);
            ItemType type = ItemType.of(archive, index);
            boolean directory = type == ItemType.DIRECTORY;

            // Links and special files are skipped by design: a symbolic link extracted as a link can point
            // outside the output directory, and a later item written "through" it would escape.
            if (!directory && type != ItemType.REGULAR_FILE && type != ItemType.UNKNOWN) {
                String kind = type.name().toLowerCase(Locale.ROOT).replace('_', ' ');
                itemErrors.add(new ItemError(index, path, "skipped: " + kind + " entries are not extracted", null));
                return;
            }

            List<String> parts;
            try {
                parts = safeComponents(path, WINDOWS);
            } catch (IllegalArgumentException unsafe) {
                itemErrors.add(new ItemError(index, path, "blocked: " + unsafe.getMessage(), null));
                return;
            }
            String displayName = path;
            if (parts.isEmpty()) {
                if (directory) {
                    return; // the archive root - it exists already
                }
                // Single-stream formats (gzip, bzip2, xz, ...) store no name; derive one from the archive
                // file name, exactly as the 7-Zip command line does.
                parts = safeComponents(fallbackName, WINDOWS);
                displayName = fallbackName;
            }

            File target = new File(outputDir, join(parts));
            // Belt and braces: the canonical path also resolves symlinks that may already exist inside the
            // output directory, so "a/passwd" is refused when "a" is a link to /etc.
            if (!isInside(outputDir, target.getCanonicalFile())) {
                itemErrors.add(new ItemError(index, path, "blocked: resolves outside the output directory", null));
                return;
            }

            if (directory) {
                if (!target.isDirectory() && !target.mkdirs()) {
                    itemErrors.add(new ItemError(index, path, "cannot create directory", null));
                }
                return; // directories - including empty ones - are created right here
            }
            targets.put(index, target);
            displayNames.put(index, displayName);
            filesPlanned++;
        }

        private String stringProperty(int index, PropID propID) throws SevenZipException {
            String value = archive.getStringProperty(index, propID);
            return value == null ? "" : value;
        }

        // -------------------------------------------------------------------------------------
        // Phase 2: stream. One extract() call. getStream() hands the engine a native file sink;
        // setOperationResult() only records the verdict - no filesystem work happens here.
        // -------------------------------------------------------------------------------------

        /** Where the bytes of one file go. Override to redirect output (tests use this). */
        protected ISequentialOutStream openOutput(File file) throws IOException {
            return new NativeFileOutStream(file); // the engine creates/truncates and writes it in C++
        }

        public ISequentialOutStream getStream(int index, ExtractAskMode mode) throws SevenZipException {
            currentIndex = index;
            currentFile = null;
            currentRecorded = false;
            if (mode != ExtractAskMode.EXTRACT) {
                return null; // a test or skip pass wants no data
            }
            File target = targets.get(index);
            if (target == null) {
                return null; // not approved by the plan (the engine is only given approved indices)
            }
            // Never overwrite silently (7-Zip's "-aos" skip-existing policy); overwriting is a deliberate
            // decision an application makes, not a default.
            if (target.exists()) {
                record(target.isDirectory() ? "a directory is in the way" : "already exists - not overwritten", null);
                return null;
            }
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                record("cannot create parent directory " + parent, null);
                return null;
            }
            ISequentialOutStream out;
            try {
                out = openOutput(target);
            } catch (IOException e) {
                record("cannot create output file", e);
                return null;
            }
            currentFile = target;
            return out;
        }

        public void prepareOperation(ExtractAskMode mode) {
            // Called before each item with the operation kind (extract/test/skip). Nothing to do here.
        }

        public void setOperationResult(ExtractOperationResult result) throws SevenZipException {
            // The engine is done with the current item. The native file has been written and its handle
            // will be closed by the engine; we only record the verdict and defer every filesystem touch.
            if (currentFile == null) {
                // We returned no stream for this item. Either we skipped it (already recorded), or the
                // engine could not decode it (e.g. encrypted without a password) and asked for nothing -
                // and the verdict it gives here is the only trace of that failure.
                if (!currentRecorded && result != ExtractOperationResult.OK && targets.containsKey(currentIndex)) {
                    record(engineVerdict(result), null);
                }
                return;
            }
            if (result == ExtractOperationResult.OK) {
                extracted.put(currentIndex, currentFile); // finished and verified; finalize it later
            } else {
                // The engine wrote (part of) the file but judged it bad - record it and bin the partial.
                record(engineVerdict(result), null);
                toDiscard.add(currentFile);
            }
        }

        /**
         * The third channel: a result the engine reports outside any single item's verdict - for a 7z
         * archive, a solid block that failed to decode after all requested files were written.
         */
        @Override
        public void reportExtractResult(ReportExtractResultIndexType indexType, int index,
                ExtractOperationResult result) {
            if (result == ExtractOperationResult.OK) {
                return;
            }
            String where = indexType == ReportExtractResultIndexType.BLOCK_INDEX ? "block #" + index
                    : indexType + " #" + index;
            itemErrors.add(new ItemError(-1, where, "engine reported " + result + " for this part of the archive", null));
        }

        public void setTotal(long total) {
            // Progress: total bytes to process. Wire this and setCompleted() to a progress bar.
        }

        public void setCompleted(long completed) {
        }

        /** The engine's verdict in words, plus the one hint that most often explains it. */
        private String engineVerdict(ExtractOperationResult result) {
            String verdict = "engine reported " + result;
            try {
                if (Boolean.TRUE.equals(archive.getProperty(currentIndex, PropID.ENCRYPTED))) {
                    verdict += " (the item is encrypted: extracting it needs a password, see ICryptoGetTextPassword)";
                }
            } catch (SevenZipException e) {
                // the verdict on its own is still correct
            }
            return verdict;
        }

        private void record(String kind, Throwable cause) {
            currentRecorded = true;
            String path = "#" + currentIndex;
            try {
                path = stringProperty(currentIndex, PropID.PATH);
            } catch (SevenZipException e) {
                // keep the index as the name
            }
            itemErrors.add(new ItemError(currentIndex, path, kind, cause));
        }

        // -------------------------------------------------------------------------------------
        // Phase 3: run the phases, then do all the filesystem work with every handle closed.
        // -------------------------------------------------------------------------------------

        /** Plan, stream, and account. Never throws: everything ends up in the {@link Report}. */
        public Report extractAll() {
            plan();
            int[] files = new int[targets.size()];
            int n = 0;
            for (int index : targets.keySet()) {
                files[n++] = index;
            }
            SevenZipException archiveError = null;
            try {
                if (files.length > 0) {
                    archive.extract(files, false, this); // ONE call, ascending indices: one pass, O(n)
                }
            } catch (SevenZipException e) {
                // The engine owns the write, so an output failure (full disk, ...) arrives here. The item
                // in progress has no verdict; bin its half-written file below.
                archiveError = e;
            } catch (RuntimeException e) {
                archiveError = new SevenZipException("Unexpected error during extraction: " + e, e);
            }
            if (currentFile != null && !extracted.containsValue(currentFile) && !toDiscard.contains(currentFile)) {
                toDiscard.add(currentFile); // extraction stopped mid-file
                if (!currentRecorded) {
                    record("extraction stopped before this file was complete", null);
                }
            }

            // Every native handle is now closed. Do the filesystem work exactly once, here.
            for (File partial : toDiscard) {
                partial.delete(); // a half-written file must not masquerade as a good one
            }
            for (Map.Entry<Integer, File> entry : extracted.entrySet()) {
                finalizeFile(entry.getKey(), entry.getValue());
            }
            return new Report(itemErrors, filesPlanned, extracted.size(),
                    filesPlanned - extracted.size() - countPlannedErrors(), archiveError);
        }

        /** Report an extracted file and give it the archive's stored timestamp (cosmetic). */
        private void finalizeFile(int index, File file) {
            try {
                Object modified = archive.getProperty(index, PropID.LAST_MODIFICATION_TIME);
                if (modified instanceof Date) {
                    file.setLastModified(((Date) modified).getTime()); // failure here is not an error
                }
                Object crc = archive.getProperty(index, PropID.CRC);
                long size = file.length();
                System.out.println(crc instanceof Integer
                        ? String.format("%9d | %10X | %s", size, ((Integer) crc) & 0xFFFFFFFFL, displayNames.get(index))
                        : String.format("%9d | %10s | %s", size, "-", displayNames.get(index)));
            } catch (SevenZipException e) {
                // the file is on disk and correct; only its reported line is incomplete
                System.out.println(String.format("%9d | %10s | %s", file.length(), "?", displayNames.get(index)));
            }
        }

        /** Planned files that failed before an OK verdict, so filesNotExtracted counts only the unknown. */
        private int countPlannedErrors() {
            int n = 0;
            for (ItemError error : itemErrors) {
                if (error.index >= 0 && targets.containsKey(error.index) && !extracted.containsKey(error.index)) {
                    n++;
                }
            }
            return n;
        }

        // -------------------------------------------------------------------------------------
        // Path rules. Small, explicit, and testable on their own. (Identical to ExtractToFolder.)
        // -------------------------------------------------------------------------------------

        static List<String> safeComponents(String entryPath, boolean windowsRules) {
            List<String> parts = new ArrayList<String>();
            for (String part : entryPath.split("[/\\\\]")) {
                if (part.isEmpty() || part.equals(".")) {
                    continue;
                }
                if (part.equals("..")) {
                    throw new IllegalArgumentException("path contains '..'");
                }
                for (int i = 0; i < part.length(); i++) {
                    char c = part.charAt(i);
                    if (c < 0x20) {
                        throw new IllegalArgumentException("path contains a control character");
                    }
                    if (windowsRules && "<>:\"|?*".indexOf(c) >= 0) {
                        throw new IllegalArgumentException("path contains '" + c + "', illegal on Windows");
                    }
                }
                if (windowsRules) {
                    if (part.endsWith(" ") || part.endsWith(".")) {
                        throw new IllegalArgumentException("Windows drops a trailing space or dot from '" + part + "'");
                    }
                    String base = part.toUpperCase(Locale.ROOT);
                    int dot = base.indexOf('.');
                    if (dot >= 0) {
                        base = base.substring(0, dot); // "CON.txt" is still the console device
                    }
                    if (base.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) {
                        throw new IllegalArgumentException("'" + part + "' is a reserved Windows device name");
                    }
                }
                parts.add(part);
            }
            return parts;
        }

        static boolean isInside(File root, File candidate) {
            String rootPath = root.getPath();
            String path = candidate.getPath();
            if (path.equals(rootPath)) {
                return true;
            }
            String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
            return path.startsWith(prefix);
        }

        static String fallbackName(String archiveName) {
            String lower = archiveName.toLowerCase(Locale.ROOT);
            for (String shorthand : new String[] { ".tgz", ".tpz", ".tbz", ".tbz2", ".txz", ".tlz", ".taz" }) {
                if (lower.endsWith(shorthand)) {
                    return archiveName.substring(0, archiveName.length() - shorthand.length()) + ".tar";
                }
            }
            int dot = archiveName.lastIndexOf('.');
            return dot > 0 ? archiveName.substring(0, dot) : archiveName + "~";
        }

        private static String join(List<String> parts) {
            StringBuilder sb = new StringBuilder();
            for (String part : parts) {
                if (sb.length() > 0) {
                    sb.append(File.separatorChar);
                }
                sb.append(part);
            }
            return sb.toString();
        }
    }

    // =============================================================================================
    // Command line
    // =============================================================================================

    /** Prints every problem, one line each, then the single most useful stack trace. */
    public static void printReport(Report report) {
        if (report.isClean()) {
            return;
        }
        System.err.println("=== extraction problems ===");
        for (ItemError error : report.itemErrors) {
            System.err.println("  " + error);
        }
        if (report.filesNotExtracted > 0) {
            System.err.println("  " + report.filesNotExtracted + " of " + report.filesPlanned + " files not extracted");
        }
        if (report.archiveError != null) {
            System.err.println("  archive error, extraction stopped: " + report.archiveError.getMessage());
        }
        Throwable primary = report.archiveError;
        for (int i = 0; primary == null && i < report.itemErrors.size(); i++) {
            primary = report.itemErrors.get(i).cause;
        }
        if (primary instanceof SevenZipException) {
            ((SevenZipException) primary).printStackTraceExtended();
        } else if (primary != null) {
            primary.printStackTrace();
        }
    }

    /** @return the process exit code: 0 = everything extracted, 1 = problems, 2 = wrong usage */
    public static int run(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java ExtractToFolderNative <archive> <output-directory>");
            return 2;
        }
        File archiveFile = new File(args[0]);
        // Open the archive itself from a file natively too: NativeFileInStream is the seekable, zero-copy
        // way to feed a local file to the engine (the counterpart of NativeFileOutStream).
        try (IInArchive archive = SevenZip.openInArchive(null, // null: detect the format
                new NativeFileInStream(archiveFile))) {
            Extractor extractor = new Extractor(archive, archiveFile.getName(), new File(args[1]));

            System.out.println("     Size |      CRC32 | Filename");
            System.out.println("----------+------------+---------");

            Report report = extractor.extractAll();
            printReport(report);
            return report.isClean() ? 0 : 1;
        } catch (SevenZipException e) {
            // Reached when the archive cannot be opened - or closed: hence the neutral wording.
            System.err.println("Archive error: " + e.getMessage());
            e.printStackTraceExtended();
            return 1;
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
