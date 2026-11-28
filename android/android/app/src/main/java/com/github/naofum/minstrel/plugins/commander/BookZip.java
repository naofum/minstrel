package com.github.naofum.minstrel.plugins.commander;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.archivers.zip.ZipMethod;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipException;

/**
 * A book (ZIP container) opened for random access.
 *
 * The path is either a plain file path or a SAF {@code content://} document URI.
 * Both are read in place through a seekable {@link FileChannel}, so only the
 * entries that are actually needed are read; nothing is copied.
 * If a provider returns a descriptor that cannot seek (e.g. a pipe from a
 * cloud provider), the document is copied to a temporary file in the cache
 * directory, which is deleted on {@link #close()}.
 *
 * Entry names without the UTF-8 flag are read as UTF-8 when they are valid
 * UTF-8, else as CP932 (windows-31j): Japanese ZIP tools (and many DAISY books)
 * write Shift_JIS names.
 *
 * Always close the instance when done (try-with-resources).
 */
public final class BookZip implements Closeable {

    private static final String TAG = "BookZip";

    private final ZipFile         zip;
    private final FileInputStream input;
    private final File            temporaryCopy;

    private BookZip(ZipFile zip, FileInputStream input, File temporaryCopy) {
        this.zip           = zip;
        this.input         = input;
        this.temporaryCopy = temporaryCopy;
    }

    public static boolean isContentUri(String path) {
        return (path != null) && path.startsWith("content://");
    }

    public static BookZip open(Context context, String path) throws IOException {
        BookZip zip = openWith(context, path, null, StandardCharsets.UTF_8);
        Charset legacy = zip.legacyNameCharset();
        if (legacy == null) {
            return zip;
        }
        // names in a legacy encoding: open again, reusing the temporary copy if any
        File copy = zip.temporaryCopy;
        zip.closeKeepingCopy();
        return openWith(context, path, copy, legacy);
    }

    private static BookZip openWith(Context context, String path, File existingCopy, Charset charset) throws IOException {
        if (existingCopy != null) {
            return openStream(new FileInputStream(existingCopy), existingCopy, charset);
        }
        if (!isContentUri(path)) {
            return openStream(new FileInputStream(path), null, charset);
        }
        Uri uri = Uri.parse(path);
        ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r");
        if (pfd == null) {
            throw new FileNotFoundException(path);
        }
        try {
            // AutoCloseInputStream closes the descriptor together with the stream
            return openStream(new ParcelFileDescriptor.AutoCloseInputStream(pfd), null, charset);
        } catch (IOException e) {
            Log.i(TAG, "descriptor not seekable, copying to cache: " + path + " (" + e + ")");
        }
        File tmp = copyToCache(context, uri, path);
        try {
            return openStream(new FileInputStream(tmp), tmp, charset);
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
    }

    private static BookZip openStream(FileInputStream input, File temporaryCopy, Charset charset) throws IOException {
        try {
            FileChannel channel = input.getChannel();
            ZipFile zip = ZipFile.builder().setSeekableByteChannel(channel).setCharset(charset).get();
            return new BookZip(zip, input, temporaryCopy);
        } catch (IOException | RuntimeException e) {
            try {
                input.close();
            } catch (IOException e2) {
                // nop
            }
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException(e);
        }
    }

    private static File copyToCache(Context context, Uri uri, String path) throws IOException {
        File tmp = File.createTempFile("book-", ".zip", context.getCacheDir());
        InputStream is = context.getContentResolver().openInputStream(uri);
        if (is == null) {
            tmp.delete();
            throw new FileNotFoundException(path);
        }
        try {
            OutputStream os = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = is.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
            } finally {
                os.close();
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            is.close();
        }
        return tmp;
    }

    /** CP932 if some name without the UTF-8 flag is not valid UTF-8, else null. */
    private Charset legacyNameCharset() {
        Enumeration<ZipArchiveEntry> e = this.zip.getEntries();
        while (e.hasMoreElements()) {
            ZipArchiveEntry entry = e.nextElement();
            if (entry.getGeneralPurposeBit().usesUTF8ForNames()) {
                continue;
            }
            byte[] raw = entry.getRawName();
            if ((raw != null) && !isAscii(raw) && !isValidUtf8(raw)) {
                return cp932();
            }
        }
        return null;
    }

    private static boolean isAscii(byte[] b) {
        for (byte x : b) {
            if ((x & 0x80) != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidUtf8(byte[] b) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static Charset cp932 = null;

    /** CP932 (windows-31j, the Windows Shift_JIS), or Shift_JIS if not available. */
    public static Charset cp932() {
        if (cp932 == null) {
            for (String name : new String[]{ "windows-31j", "MS932", "Shift_JIS" }) {
                try {
                    if (Charset.isSupported(name)) {
                        cp932 = Charset.forName(name);
                        break;
                    }
                } catch (Exception ex) {
                    // nop
                }
            }
            if (cp932 == null) {
                cp932 = StandardCharsets.UTF_8;
            }
        }
        return cp932;
    }

    /** All entries, in the order of the central directory. */
    public List<ZipArchiveEntry> entries() {
        List<ZipArchiveEntry> list = new ArrayList<ZipArchiveEntry>();
        Enumeration<ZipArchiveEntry> e = this.zip.getEntries();
        while (e.hasMoreElements()) {
            list.add(e.nextElement());
        }
        return list;
    }

    /** The entry with the given name, or null. */
    public ZipArchiveEntry getEntry(String name) {
        return this.zip.getEntry(name);
    }

    public InputStream getInputStream(ZipArchiveEntry entry) throws IOException {
        // zstd / XZ / ... would need optional libraries that are not bundled
        // (NoClassDefFoundError): books only use stored or deflated entries
        int method = entry.getMethod();
        if ((method != ZipMethod.STORED.getCode())
                && (method != ZipMethod.DEFLATED.getCode())
                && (method != ZipMethod.ENHANCED_DEFLATED.getCode())) {
            throw new ZipException("unsupported compression method " + method + ": " + entry.getName());
        }
        return this.zip.getInputStream(entry);
    }

    // close, but keep the temporary copy (it is reopened with another charset)
    private void closeKeepingCopy() {
        try {
            this.zip.close();
        } catch (IOException e) {
            // nop
        }
        try {
            this.input.close();
        } catch (IOException e) {
            // nop
        }
    }

    @Override
    public void close() {
        try {
            this.zip.close();
        } catch (IOException e) {
            // nop
        }
        try {
            this.input.close();
        } catch (IOException e) {
            // nop
        }
        if (this.temporaryCopy != null) {
            this.temporaryCopy.delete();
        }
    }
}
