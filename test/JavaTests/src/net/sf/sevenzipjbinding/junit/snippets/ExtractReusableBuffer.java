package net.sf.sevenzipjbinding.junit.snippets;

/* BEGIN_SNIPPET(ExtractReusableBuffer) */
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;

import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IReusableBufferOutStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

public class ExtractReusableBuffer {

    // An IReusableBufferOutStream gets 7-Zip-JBinding's own buffer handed back on every call
    // (valid bytes in reusedBuffer[offset .. offset+length-1]) instead of a fresh byte[] per
    // chunk. It must consume the bytes before returning — the next call overwrites them.
    // No allocation per chunk during extraction (issue #104 / #109).
    private static final class Consumer implements IReusableBufferOutStream {
        final CRC32 crc = new CRC32();
        long bytes = 0;
        final Set<Integer> buffers = new HashSet<Integer>();

        public int write(byte[] reusedBuffer, int offset, int length) throws SevenZipException {
            buffers.add(System.identityHashCode(reusedBuffer)); // which array instance did we get?
            crc.update(reusedBuffer, offset, length);
            bytes += length;
            return length; // must return the number of bytes accepted
        }
    }

    public static void main(String[] args) {
        IInArchive inArchive = null;
        try {
            // A ~1 MB item, so extraction spans many chunks.
            ByteArrayStream archive = buildArchive();
            inArchive = SevenZip.openInArchive(null, archive);

            Consumer consumer = new Consumer();
            ExtractOperationResult result = inArchive.extractSlow(0, consumer);

            System.out.println("Result: " + result);
            System.out.println("Extracted bytes: " + consumer.bytes);
            System.out.println("CRC32: " + String.format("%08X", consumer.crc.getValue()));
            System.out.println("Distinct buffer arrays 7-Zip used: " + consumer.buffers.size());
        } catch (SevenZipException e) {
            System.err.println("7z-Error occurs: " + e.getMessage());
        } finally {
            if (inArchive != null) {
                try {
                    inArchive.close();
                } catch (SevenZipException e) {
                    System.err.println("Error closing archive: " + e);
                }
            }
        }
    }

    // Build a 7z holding one ~1 MB compressible item, fully in memory.
    private static ByteArrayStream buildArchive() throws SevenZipException {
        final byte[] data = new byte[1_000_000];
        for (int i = 0; i < data./*f*/length/**/; i++) {
            data[i] = (byte) ('A' + (i % 32));
        }
        ByteArrayStream out = new ByteArrayStream(2 * 1024 * 1024);
        net.sf.sevenzipjbinding.IOutCreateArchive<net.sf.sevenzipjbinding.IOutItemAllFormats> arc = //
                SevenZip.openOutArchive(net.sf.sevenzipjbinding.ArchiveFormat.SEVEN_ZIP);
        try {
            arc.createArchive(out, 1,
                    new net.sf.sevenzipjbinding.IOutCreateCallback<net.sf.sevenzipjbinding.IOutItemAllFormats>() {
                        public net.sf.sevenzipjbinding.IOutItemAllFormats getItemInformation(int index,
                                net.sf.sevenzipjbinding.impl.OutItemFactory<net.sf.sevenzipjbinding.IOutItemAllFormats> f) {
                            net.sf.sevenzipjbinding.IOutItemAllFormats item = f.createOutItem();
                            item.setPropertyPath("big.txt");
                            item.setDataSize((long) data./*f*/length/**/);
                            return item;
                        }

                        public net.sf.sevenzipjbinding.ISequentialInStream getStream(int index) {
                            return new ByteArrayStream(data, false);
                        }

                        public void setOperationResult(boolean ok) {
                        }

                        public void setTotal(long total) {
                        }

                        public void setCompleted(long complete) {
                        }
                    });
        } finally {
            try {
                arc.close();
            } catch (java.io.IOException e) {
                throw new SevenZipException(e);
            }
        }
        out.rewind();
        return out;
    }
}
/* END_SNIPPET */
