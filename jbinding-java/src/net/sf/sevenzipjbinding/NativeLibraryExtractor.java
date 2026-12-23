package net.sf.sevenzipjbinding;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Extracts the native libraries of a platform jar into a temporary directory, safe against other JVMs doing the same
 * at the same time.
 * <p>
 * The libraries live in <code>&lt;tmp&gt;/SevenZipJBinding-&lt;user&gt;-&lt;build-ref&gt;/</code>. Once this directory
 * exists, it is complete: it is filled under a unique name and then renamed into place in one atomic step, so another
 * JVM sees either no directory or all libraries, and a library is never rewritten under a JVM that already loaded it.
 * <ol>
 * <li>If the directory exists, belongs to the current user, isn't writable by others and all libraries match their
 * SHA-1 hashes, it is used.</li>
 * <li>If it exists but doesn't match (a development build with the same build reference, or a temp cleaner deleted a
 * file), and belongs to the current user, it is renamed away, deleted and created again.</li>
 * <li>Otherwise the libraries are copied into a new unique directory (mode 0700 on POSIX systems) and that is renamed
 * to the final name. If the rename fails because another JVM was faster, its directory is checked and used.</li>
 * <li>If the directory can't be used or created after {@value #MAX_ATTEMPTS} attempts (it belongs to another user, it
 * is writable by others, or the rename keeps failing, for example while a virus scanner holds the new files), the
 * libraries are loaded from the unique directory, which is then left behind. A warning is printed to
 * <code>System.err</code>.</li>
 * </ol>
 * Kept separate from {@link SevenZip}: <code>java.nio.file</code> is missing on Android before 8.0, and Android apps
 * load the libraries themselves.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
final class NativeLibraryExtractor {
    static final int MAX_ATTEMPTS = 3;
    static final String DIRECTORY_PREFIX = "SevenZipJBinding-";

    /**
     * Test hook, set by reflection: the count of the following renames into place that fail as if a virus scanner
     * held the new files.
     */
    static int simulatedRenameFailures;

    private static final Random RANDOM = newRandom();

    /**
     * A {@link Random} that differs between JVMs started at the same moment: {@link Random#Random()} seeds only with
     * {@link System#nanoTime()} and a per-JVM counter, so the process ID is mixed in.
     *
     * @return a new random generator
     */
    static Random newRandom() {
        return new Random(seed(new Random().nextLong(), processId()));
    }

    static long seed(long baseSeed, long processId) {
        return baseSeed ^ (processId * 0x9E3779B97F4A7C15L);
    }

    /**
     * The ID of this process, found through reflection so that every runtime can load this class:
     * <code>ProcessHandle</code> (Java 9+), the runtime MXBean name <code>pid@host</code> (Java 8),
     * <code>android.os.Process.myPid()</code>, <code>/proc/self</code>.
     *
     * @return the process ID, <code>-1</code> if unknown
     */
    static long processId() {
        try {
            Class<?> processHandle = Class.forName("java.lang.ProcessHandle");
            Object current = processHandle.getMethod("current").invoke(null);
            return ((Long) processHandle.getMethod("pid").invoke(current)).longValue();
        } catch (Throwable e) {
            // Java 8
        }
        try {
            Object runtime = Class.forName("java.lang.management.ManagementFactory").getMethod("getRuntimeMXBean")
                    .invoke(null);
            String name = (String) Class.forName("java.lang.management.RuntimeMXBean").getMethod("getName")
                    .invoke(runtime);
            int at = name.indexOf('@');
            if (at > 0) {
                return Long.parseLong(name.substring(0, at));
            }
        } catch (Throwable e) {
            // Android
        }
        try {
            return ((Integer) Class.forName("android.os.Process").getMethod("myPid").invoke(null)).longValue();
        } catch (Throwable e) {
            // Not Android
        }
        try {
            return Long.parseLong(new File("/proc/self").getCanonicalFile().getName());
        } catch (Throwable e) {
            return -1;
        }
    }

    private final String platform;
    private final List<String> libraryNames;
    private final List<String> libraryHashes;
    private final File tmpDirectory;
    private final String buildRef;
    private String directoryName;
    private boolean currentUserProbed;
    private UserPrincipal currentUser;
    private Integer currentUid;

    NativeLibraryExtractor(String platform, List<String> libraryNames, List<String> libraryHashes,
            File tmpDirectory, String buildRef) {
        this.platform = platform;
        this.libraryNames = libraryNames;
        this.libraryHashes = libraryHashes;
        this.tmpDirectory = tmpDirectory;
        this.buildRef = buildRef;
    }

    /**
     * Name of the directory holding the libraries: <code>SevenZipJBinding-&lt;user&gt;-&lt;build-ref&gt;</code>.
     *
     * @param userPart
     *            the user, see {@link #userPartForPath(String, Integer)}
     * @param buildRef
     *            build reference of the platform jar
     * @return the directory name
     */
    static String directoryName(String userPart, String buildRef) {
        return DIRECTORY_PREFIX + userPart + "-" + buildRef;
    }

    /**
     * The user part of the directory name: the user name with unsafe characters replaced by <code>_</code>. A user
     * without a name (a uid without a passwd entry, e.g. a container started with <code>-u &lt;uid&gt;</code>) has the
     * <code>user.name</code> <code>?</code>: then <code>uid&lt;uid&gt;</code>, so that two such users don't share a
     * name.
     *
     * @param userName
     *            value of <code>user.name</code>
     * @param uid
     *            uid of the current user, <code>null</code> if unknown
     * @return the user part, never empty
     */
    static String userPartForPath(String userName, Integer uid) {
        if (userName == null) {
            userName = "";
        }
        if (uid != null && (userName.length() == 0 || userName.equals("?"))) {
            return "uid" + uid;
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < userName.length() && result.length() < 64; i++) {
            char c = userName.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.'
                    || c == '_' || c == '-';
            result.append(safe ? c : '_');
        }
        return result.length() == 0 ? "unknown" : result.toString();
    }

    /**
     * Find or create the directory with the libraries.
     *
     * @return the directory holding all libraries, verified
     * @throws SevenZipNativeInitializationException
     *             if a library can't be read from the platform jar, doesn't match its hash or can't be written
     */
    File extract() throws SevenZipNativeInitializationException {
        String userName = System.getProperty("user.name", "");
        Integer uid = null;
        if (userName.length() == 0 || userName.equals("?")) {
            probeCurrentUser();
            uid = currentUid;
        }
        directoryName = directoryName(userPartForPath(userName, uid), buildRef);
        Path finalDirectory = tmpDirectory.toPath().resolve(directoryName);
        Path privateDirectory = null;
        try {
            String reason = null;
            for (int attempt = 1;; attempt++) {
                if (Files.exists(finalDirectory, LinkOption.NOFOLLOW_LINKS)) {
                    String problem = whyNotUsable(finalDirectory);
                    if (problem == null) {
                        return finalDirectory.toFile();
                    }
                    reason = problem;
                    if (attempt > MAX_ATTEMPTS || !isOwnedByCurrentUser(finalDirectory)) {
                        break;
                    }
                    moveAwayAndDelete(finalDirectory);
                }
                if (privateDirectory == null) {
                    privateDirectory = createAndFillUniqueDirectory();
                }
                if (renameIntoPlace(privateDirectory, finalDirectory)) {
                    privateDirectory = null;
                    return finalDirectory.toFile();
                }
                reason = "renaming '" + privateDirectory + "' to '" + finalDirectory + "' failed";
                if (attempt >= MAX_ATTEMPTS) {
                    break;
                }
            }
            if (privateDirectory == null) {
                privateDirectory = createAndFillUniqueDirectory();
            }
            System.err.println("7-Zip-JBinding: WARNING: can't use '" + finalDirectory + "' for the native libraries ("
                    + reason + "). Using a private copy in '" + privateDirectory
                    + "' instead. It isn't reused: delete it when the JVM has ended.");
            File result = privateDirectory.toFile();
            privateDirectory = null;
            return result;
        } finally {
            if (privateDirectory != null) {
                deleteRecursively(privateDirectory);
            }
        }
    }

    /**
     * @return <code>null</code> if the directory can be used, otherwise the reason why not
     */
    private String whyNotUsable(Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return "not a directory";
        }
        PosixFileAttributes posixAttributes = posixAttributes(directory);
        if (posixAttributes != null) {
            UserPrincipal owner = posixAttributes.owner();
            if (!isCurrentUser(owner)) {
                return "owned by '" + owner.getName() + "'";
            }
            Set<PosixFilePermission> permissions = posixAttributes.permissions();
            if (permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
                return "writable by other users";
            }
        }
        for (int i = 0; i < libraryNames.size(); i++) {
            Path library = directory.resolve(libraryNames.get(i));
            if (!Files.isRegularFile(library, LinkOption.NOFOLLOW_LINKS)) {
                return "library '" + libraryNames.get(i) + "' missing";
            }
            String hash = hashOf(library.toFile());
            if (!libraryHashes.get(i).equals(hash)) {
                return "library '" + libraryNames.get(i) + "' differs from the platform jar (development build?)";
            }
        }
        return null;
    }

    private static PosixFileAttributes posixAttributes(Path path) {
        PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            return null; // Windows: %TEMP% belongs to the user anyway
        }
        try {
            return view.readAttributes();
        } catch (IOException e) {
            return null;
        }
    }

    private boolean isOwnedByCurrentUser(Path path) {
        PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            return true;
        }
        try {
            return isCurrentUser(view.readAttributes().owner());
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Compares with the owner of a file this JVM creates, not with <code>user.name</code>: a user without a name (a
     * container started with <code>-u &lt;uid&gt;</code> and no passwd entry) has <code>user.name</code>
     * <code>?</code>, while the owner of its files is reported as the uid.
     */
    private boolean isCurrentUser(UserPrincipal owner) {
        probeCurrentUser();
        if (currentUser != null) {
            return owner.equals(currentUser);
        }
        return owner.getName().equals(System.getProperty("user.name"));
    }

    /**
     * Sets {@link #currentUser} and, where the <code>unix</code> attribute view exists, {@link #currentUid} from a file
     * this JVM creates (once).
     */
    private void probeCurrentUser() {
        if (currentUserProbed) {
            return;
        }
        currentUserProbed = true;
        Path probe = null;
        try {
            probe = Files.createTempFile(tmpDirectory.toPath(), DIRECTORY_PREFIX + "owner-", ".tmp");
            currentUser = Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS);
            try {
                currentUid = (Integer) Files.getAttribute(probe, "unix:uid", LinkOption.NOFOLLOW_LINKS);
            } catch (RuntimeException e) {
                // No 'unix' view (Windows, some JVMs): the name stays
            }
        } catch (IOException e) {
            // Can't create a file: the extraction fails later with a clear message
        } catch (UnsupportedOperationException e) {
            // No owners
        } finally {
            if (probe != null) {
                probe.toFile().delete();
            }
        }
    }

    private void moveAwayAndDelete(Path directory) {
        Path trash = tmpDirectory.toPath()
                .resolve(directoryName + "-old-" + Integer.toHexString(RANDOM.nextInt() & 0x7fffffff));
        try {
            Files.move(directory, trash, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            return; // Another JVM moved it away first, or a library in it is in use (Windows)
        }
        deleteRecursively(trash);
    }

    private static boolean renameIntoPlace(Path source, Path target) {
        synchronized (NativeLibraryExtractor.class) {
            if (simulatedRenameFailures > 0) {
                simulatedRenameFailures--;
                return false;
            }
        }
        try {
            // Never replaces a non-empty directory: rename(2) fails, so does MoveFileEx for directories
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private Path createAndFillUniqueDirectory() throws SevenZipNativeInitializationException {
        Path directory;
        try {
            // POSIX: created with mode 0700
            directory = Files.createTempDirectory(tmpDirectory.toPath(), directoryName + "-");
        } catch (IOException e) {
            throw SevenZip.initException(e,
                    "can't create a directory for the native libraries in '" + tmpDirectory.getAbsolutePath() + "'");
        }
        boolean ok = false;
        try {
            for (int i = 0; i < libraryNames.size(); i++) {
                copyAndVerify(libraryNames.get(i), libraryHashes.get(i), directory.resolve(libraryNames.get(i)));
            }
            ok = true;
            return directory;
        } finally {
            if (!ok) {
                deleteRecursively(directory);
            }
        }
    }

    private void copyAndVerify(String libraryName, String expectedHash, Path target)
            throws SevenZipNativeInitializationException {
        InputStream libraryInputStream = SevenZip.class.getResourceAsStream("/" + platform + "/" + libraryName);
        if (libraryInputStream == null) {
            throw SevenZip.initException(null, "error loading native library '" + libraryName
                    + "' from a jar-file 'sevenzipjbinding-<Platform>.jar'.");
        }
        MessageDigest digest = sha1();
        try {
            try (InputStream in = libraryInputStream; OutputStream out = new FileOutputStream(target.toFile())) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
        } catch (IOException e) {
            throw SevenZip.initException(e,
                    "can't copy native library out of a resource file to the temporary location: '" + target + "'");
        }
        String hash = toHex(digest.digest());
        if (!expectedHash.equals(hash)) {
            throw SevenZip.initException(null, "native library '" + libraryName + "' of the platform jar has SHA-1 "
                    + hash + ", but 'sevenzipjbinding-lib.properties' lists " + expectedHash);
        }
    }

    private static MessageDigest sha1() throws SevenZipNativeInitializationException {
        try {
            return MessageDigest.getInstance("SHA1");
        } catch (NoSuchAlgorithmException e) {
            throw SevenZip.initException(e, "Error initializing SHA1 algorithm");
        }
    }

    /**
     * @return the hash as lower-case hex, <code>null</code> if the file can't be read
     */
    private static String hashOf(File file) {
        try {
            MessageDigest digest = sha1();
            try (InputStream in = Files.newInputStream(file.toPath())) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return toHex(digest.digest());
        } catch (IOException e) {
            return null;
        } catch (SevenZipNativeInitializationException e) {
            return null;
        }
    }

    static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) {
            result.append(String.format("%1$02x", 0xFF & b));
        }
        return result.toString();
    }

    /**
     * Delete quietly; symbolic links are deleted, never followed.
     */
    private static void deleteRecursively(Path path) {
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // Leftovers in the temporary directory are harmless
        }
    }

    static List<File> libraryFiles(File directory, List<String> libraryNames) {
        List<File> result = new ArrayList<File>(libraryNames.size());
        for (String name : libraryNames) {
            result.add(new File(directory, name));
        }
        return result;
    }
}
