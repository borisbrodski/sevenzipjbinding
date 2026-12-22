package net.sf.sevenzipjbinding.junit.compression;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Date;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchiveTar;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.IOutItemBase;
import net.sf.sevenzipjbinding.IOutItemTar;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Symbolic and hard links of a Tar archive survive an update of their properties: <code>OutItemFactory
 * .createOutItemAndCloneProperties()</code> clones {@link PropID#SYM_LINK} and {@link PropID#HARD_LINK} like all other
 * properties. Before, a link whose properties were updated silently became an empty regular file.
 */
public class UpdateTarLinksTest extends JUnitNativeTestBase<VoidContext> {
    private static final byte[] FILE_CONTENT = "file content".getBytes();
    private static final byte[] NEW_CONTENT = "new content of the former link".getBytes();
    private static final Date OLD_TIME = new Date(1000000000000L);
    private static final Date NEW_TIME = new Date(1500000000000L);

    private static final int FILE = 0;
    private static final int SYM_LINK = 1;
    private static final int HARD_LINK = 2;

    private static abstract class CallbackBase<T extends IOutItemBase> implements IOutCreateCallback<T> {
        public void setOperationResult(boolean operationResultOk) {
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }
    }

    /** Callback of the updates: index <code>replaceWithFile</code> (if not -1) gets new content, all get NEW_TIME. */
    private static class UpdateCallback extends CallbackBase<IOutItemTar> {
        private final int replaceWithFile;

        UpdateCallback(int replaceWithFile) {
            this.replaceWithFile = replaceWithFile;
        }

        public IOutItemTar getItemInformation(int index, OutItemFactory<IOutItemTar> outItemFactory)
                throws SevenZipException {
            IOutItemTar outItem = outItemFactory.createOutItemAndCloneProperties(index);
            outItem.setPropertyLastModificationTime(NEW_TIME);
            if (index == replaceWithFile) {
                outItem.setUpdateIsNewData(true);
                outItem.setDataSize((long) NEW_CONTENT.length);
                outItem.setPropertySymLink(null);
                outItem.setPropertyHardLink(null);
            }
            return outItem;
        }

        public ISequentialInStream getStream(int index) {
            assertEquals(replaceWithFile, index);
            return new ByteArrayStream(NEW_CONTENT, false);
        }
    }

    @Test
    public void propertyUpdateKeepsLinks() throws Exception {
        IInArchive inArchive = updateTar(createTar(), new UpdateCallback(-1));

        assertEquals(3, inArchive.getNumberOfItems());
        assertFile(inArchive, FILE, "file", FILE_CONTENT);
        assertEquals("target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
        assertEquals("file", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
        for (int i = 0; i < 3; i++) {
            assertEquals(NEW_TIME, inArchive.getProperty(i, PropID.LAST_MODIFICATION_TIME));
        }
    }

    @Test
    public void propertyUpdateKeepsLinksGenericCallback() throws Exception {
        IInArchive oldArchive = closeLater(SevenZip.openInArchive(ArchiveFormat.TAR, createTar()));
        ByteArrayStream updated = new ByteArrayStream(100000);
        oldArchive.getConnectedOutArchive().updateItems(updated, oldArchive.getNumberOfItems(),
                new CallbackBase<IOutItemAllFormats>() {
                    public IOutItemAllFormats getItemInformation(int index,
                            OutItemFactory<IOutItemAllFormats> outItemFactory) throws SevenZipException {
                        IOutItemAllFormats outItem = outItemFactory.createOutItemAndCloneProperties(index);
                        outItem.setPropertyLastModificationTime(NEW_TIME);
                        return outItem;
                    }

                    public ISequentialInStream getStream(int index) {
                        throw new AssertionError("No new data expected");
                    }
                });
        updated.rewind();
        IInArchive inArchive = closeLater(SevenZip.openInArchive(ArchiveFormat.TAR, updated));

        assertEquals("target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
        assertEquals("file", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
        assertEquals(NEW_TIME, inArchive.getProperty(SYM_LINK, PropID.LAST_MODIFICATION_TIME));
    }

    @Test
    public void cloneCopiesLinks() throws Exception {
        final IOutItemTar[] clones = new IOutItemTar[3];
        updateTar(createTar(), new CallbackBase<IOutItemTar>() {
            public IOutItemTar getItemInformation(int index, OutItemFactory<IOutItemTar> outItemFactory)
                    throws SevenZipException {
                clones[index] = outItemFactory.createOutItemAndCloneProperties(index);
                return clones[index];
            }

            public ISequentialInStream getStream(int index) {
                throw new AssertionError("No new data expected");
            }
        });
        assertNull(clones[FILE].getPropertySymLink());
        assertNull(clones[FILE].getPropertyHardLink());
        assertEquals("target", clones[SYM_LINK].getPropertySymLink());
        assertNull(clones[SYM_LINK].getPropertyHardLink());
        assertNull(clones[HARD_LINK].getPropertySymLink());
        assertEquals("file", clones[HARD_LINK].getPropertyHardLink());
    }

    /** New properties without the link properties keep the links (7-Zip keeps the type of the old item). */
    @Test
    public void propertyUpdateWithoutLinkPropertiesKeepsLinks() throws Exception {
        IInArchive inArchive = updateTar(createTar(), new PropertiesOnlyCallback() {
            @Override
            void setLinks(int index, IOutItemTar outItem) {
            }
        });
        assertFile(inArchive, FILE, "file", FILE_CONTENT);
        assertEquals("target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
        assertEquals("file", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
    }

    @Test
    public void propertyUpdateChangesLinkTargets() throws Exception {
        IInArchive inArchive = updateTar(createTar(), new PropertiesOnlyCallback() {
            @Override
            void setLinks(int index, IOutItemTar outItem) {
                if (index == SYM_LINK) {
                    outItem.setPropertySymLink("new-target");
                } else if (index == HARD_LINK) {
                    outItem.setPropertyHardLink("symlink");
                }
            }
        });
        assertFile(inArchive, FILE, "file", FILE_CONTENT);
        assertEquals("new-target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
        assertEquals("symlink", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
    }

    /** The old data of a file that becomes a link with new properties isn't copied after the link's header. */
    @Test
    public void propertyUpdateTurnsFileIntoLink() throws Exception {
        for (final boolean hardLink : new boolean[] { false, true }) {
            IInArchive inArchive = updateTar(createTar(), new PropertiesOnlyCallback() {
                @Override
                void setLinks(int index, IOutItemTar outItem) {
                    if (index == FILE && hardLink) {
                        outItem.setPropertyHardLink("hardlink");
                    } else if (index == FILE) {
                        outItem.setPropertySymLink("file-target");
                    }
                }
            });
            assertEquals(3, inArchive.getNumberOfItems());
            assertEquals("file", inArchive.getProperty(FILE, PropID.PATH));
            assertEquals(hardLink ? null : "file-target", inArchive.getProperty(FILE, PropID.SYM_LINK));
            assertEquals(hardLink ? "hardlink" : null, inArchive.getProperty(FILE, PropID.HARD_LINK));
            assertEquals("symlink", inArchive.getProperty(SYM_LINK, PropID.PATH));
            assertEquals("target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
            assertEquals("hardlink", inArchive.getProperty(HARD_LINK, PropID.PATH));
            assertEquals("file", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
        }
    }

    /** New properties (no new data), set without cloning: path and time, links by {@link #setLinks}. */
    private static abstract class PropertiesOnlyCallback extends CallbackBase<IOutItemTar> {
        public IOutItemTar getItemInformation(int index, OutItemFactory<IOutItemTar> outItemFactory)
                throws SevenZipException {
            IOutItemTar outItem = outItemFactory.createOutItem(index);
            outItem.setUpdateIsNewProperties(true);
            outItem.setPropertyPath(index == FILE ? "file" : index == SYM_LINK ? "symlink" : "hardlink");
            outItem.setPropertyLastModificationTime(NEW_TIME);
            setLinks(index, outItem);
            return outItem;
        }

        abstract void setLinks(int index, IOutItemTar outItem);

        public ISequentialInStream getStream(int index) {
            throw new AssertionError("No new data expected");
        }
    }

    @Test
    public void newDataReplacesSymLinkWithFile() throws Exception {
        IInArchive inArchive = updateTar(createTar(), new UpdateCallback(SYM_LINK));

        assertFile(inArchive, SYM_LINK, "symlink", NEW_CONTENT);
        assertEquals("file", inArchive.getProperty(HARD_LINK, PropID.HARD_LINK));
    }

    @Test
    public void newDataReplacesHardLinkWithFile() throws Exception {
        IInArchive inArchive = updateTar(createTar(), new UpdateCallback(HARD_LINK));

        assertFile(inArchive, HARD_LINK, "hardlink", NEW_CONTENT);
        assertEquals("target", inArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
    }

    private void assertFile(IInArchive inArchive, int index, String path, byte[] content) throws SevenZipException {
        assertEquals(path, inArchive.getProperty(index, PropID.PATH));
        assertNull(inArchive.getProperty(index, PropID.SYM_LINK));
        assertNull(inArchive.getProperty(index, PropID.HARD_LINK));
        ByteArrayStream extracted = new ByteArrayStream(100000);
        assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(index, extracted));
        assertArrayEquals(content, extracted.getBytes());
    }

    private IInArchive updateTar(ByteArrayStream tar, IOutCreateCallback<IOutItemTar> callback) throws Exception {
        IInArchive oldArchive = closeLater(SevenZip.openInArchive(ArchiveFormat.TAR, tar));
        assertEquals("target", oldArchive.getProperty(SYM_LINK, PropID.SYM_LINK));
        assertEquals("file", oldArchive.getProperty(HARD_LINK, PropID.HARD_LINK));

        ByteArrayStream updated = new ByteArrayStream(100000);
        oldArchive.getConnectedOutArchiveTar().updateItems(updated, oldArchive.getNumberOfItems(), callback);
        updated.rewind();
        return closeLater(SevenZip.openInArchive(ArchiveFormat.TAR, updated));
    }

    /** A Tar with a regular file "file", a symbolic link "symlink" -> "target" and a hard link "hardlink" -> "file". */
    private ByteArrayStream createTar() throws Exception {
        ByteArrayStream tar = new ByteArrayStream(100000);
        IOutCreateArchiveTar outArchive = closeLater(SevenZip.openOutArchiveTar());
        outArchive.createArchive(tar, 3, new CallbackBase<IOutItemTar>() {
            public IOutItemTar getItemInformation(int index, OutItemFactory<IOutItemTar> outItemFactory) {
                IOutItemTar outItem = outItemFactory.createOutItem();
                outItem.setPropertyLastModificationTime(OLD_TIME);
                switch (index) {
                case FILE:
                    outItem.setPropertyPath("file");
                    outItem.setDataSize((long) FILE_CONTENT.length);
                    break;
                case SYM_LINK:
                    outItem.setPropertyPath("symlink");
                    outItem.setPropertySymLink("target");
                    outItem.setDataSize(0L);
                    break;
                default:
                    outItem.setPropertyPath("hardlink");
                    outItem.setPropertyHardLink("file");
                    outItem.setDataSize(0L);
                }
                return outItem;
            }

            public ISequentialInStream getStream(int index) {
                return new ByteArrayStream(index == FILE ? FILE_CONTENT : new byte[0], false);
            }
        });
        tar.rewind();
        return tar;
    }
}
