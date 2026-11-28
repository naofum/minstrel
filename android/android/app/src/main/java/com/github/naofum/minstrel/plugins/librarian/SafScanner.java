package com.github.naofum.minstrel.plugins.librarian;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import com.github.naofum.minstrel.plugins.commander.BookZip;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Scans folders registered through SAF (ACTION_OPEN_DOCUMENT_TREE) and reads
 * the books in place. The document URI is used as the publication path.
 */
public class SafScanner {

    private static final String TAG       = "SafScanner";
    private static final int    MAX_DEPTH = 10;

    private final Context             context;
    private final List<String>        formats;
    private final List<FormatHandler> handlers;
    private final boolean             ignoreHidden;
    private final JSONObject          cache;
    private final List<Publication>   publications;
    private final List<String>        reused;

    public SafScanner(Context context, List<String> formats, List<FormatHandler> handlers, boolean ignoreHidden,
                      JSONObject cache, List<Publication> publications, List<String> reused) {
        this.context      = context;
        this.formats      = formats;
        this.handlers     = handlers;
        this.ignoreHidden = ignoreHidden;
        this.cache        = cache;
        this.publications = publications;
        this.reused       = reused;
    }

    /** Tree URIs with a persisted read permission, i.e. the registered folders. */
    public static List<Uri> getRegisteredFolders(Context context) {
        List<Uri> trees = new ArrayList<Uri>();
        for (UriPermission perm : context.getContentResolver().getPersistedUriPermissions()) {
            Uri uri = perm.getUri();
            if (perm.isReadPermission() && DocumentsContract.isTreeUri(uri)) {
                trees.add(uri);
            }
        }
        return trees;
    }

    public void scanTree(Uri treeUri) {
        try {
            scanDocument(treeUri, DocumentsContract.getTreeDocumentId(treeUri), 0);
        } catch (Exception e) {
            // e.g. the folder was deleted or the permission was revoked
            Log.w(TAG, "scanTree failed: " + treeUri, e);
        }
    }

    private void scanDocument(Uri treeUri, String parentDocumentId, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        }
        ContentResolver resolver = this.context.getContentResolver();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId);
        List<String> subdirectories = new ArrayList<String>();
        Cursor cursor = resolver.query(childrenUri, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED }, null, null, null);
        if (cursor == null) {
            return;
        }
        try {
            while (cursor.moveToNext()) {
                String documentId   = cursor.getString(0);
                String name         = cursor.getString(1);
                String mime         = cursor.getString(2);
                long   size         = cursor.isNull(3) ? 0 : cursor.getLong(3);
                long   lastModified = cursor.isNull(4) ? 0 : cursor.getLong(4);
                if ((documentId == null) || (name == null)) {
                    continue;
                }
                if (this.ignoreHidden && name.startsWith(".")) {
                    continue;
                }
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    subdirectories.add(documentId);
                    continue;
                }
                String lower = name.toLowerCase();
                for (int i = 0; i < this.handlers.size(); i++) {
                    FormatHandler fh = this.handlers.get(i);
                    if (fh.isParsable(lower)) {
                        Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
                        handleBook(documentUri.toString(), name, size, lastModified, this.formats.get(i), fh);
                        break;
                    }
                }
            }
        } finally {
            cursor.close();
        }
        for (String documentId : subdirectories) {
            scanDocument(treeUri, documentId, depth + 1);
        }
    }

    private void handleBook(String path, String name, long size, long lastModified, String format, FormatHandler fh) {
        if (isUnchanged(path, size, lastModified, format)) {
            this.reused.add(path);
            return;
        }
        // read in place: only the entries needed for the metadata and the cover
        try (BookZip zip = BookZip.open(this.context, path)) {
            Publication p = fh.parseFile(zip, path, name, size, lastModified);
            if (p.isValid()) {
                this.publications.add(p);
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot read " + path, e);
        }
    }

    // same check as for files: size, modification time, format and thumbnail
    private boolean isUnchanged(String path, long size, long lastModified, String format) {
        if (this.cache == null) {
            return false;
        }
        JSONObject known = this.cache.optJSONObject(path);
        if (known == null) {
            return false;
        }
        long knownLastModified = known.optLong("lastModified", 0);
        if ((knownLastModified == 0) || (knownLastModified != lastModified)) {
            return false;
        }
        if (known.optLong("size", -1) != size) {
            return false;
        }
        if (!format.equals(known.optString("mainFormat", ""))) {
            return false;
        }
        String thumbnail = known.optString("thumbnail", "");
        return thumbnail.isEmpty() || new File(thumbnail).isFile();
    }
}
