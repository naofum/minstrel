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
import java.nio.channels.FileChannel;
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
        if (!isContentUri(path)) {
            return openStream(new FileInputStream(path), null);
        }
        Uri uri = Uri.parse(path);
        ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r");
        if (pfd == null) {
            throw new FileNotFoundException(path);
        }
        try {
            // AutoCloseInputStream closes the descriptor together with the stream
            return openStream(new ParcelFileDescriptor.AutoCloseInputStream(pfd), null);
        } catch (IOException e) {
            Log.i(TAG, "descriptor not seekable, copying to cache: " + path + " (" + e + ")");
        }
        File tmp = copyToCache(context, uri, path);
        try {
            return openStream(new FileInputStream(tmp), tmp);
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
    }

    private static BookZip openStream(FileInputStream input, File temporaryCopy) throws IOException {
        try {
            FileChannel channel = input.getChannel();
            ZipFile zip = ZipFile.builder().setSeekableByteChannel(channel).get();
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
