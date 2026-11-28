package com.github.naofum.minstrel.plugins;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.github.naofum.minstrel.plugins.librarian.SafScanner;
import com.github.naofum.minstrel.plugins.commander.Storage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * SAF-based book importer.
 *
 *  - importDocuments():  ACTION_OPEN_DOCUMENT (multi-select single files)
 *  - importDirectory():  ACTION_OPEN_DOCUMENT_TREE (a whole folder, permission persisted)
 *  - handleOpenWithIntent(): called by MainActivity when the app is opened
 *    with an ACTION_VIEW intent from a file manager ("Open with Minstrel").
 *
 * Selected books are copied into the app library directory
 * (files/minstrel/) so the existing path-based Librarian/Unzipper
 * pipeline keeps working unchanged.
 */
@CapacitorPlugin(name = "Importer")
public class ImporterPlugin extends Plugin {

    private static final String TAG = "ImporterPlugin";

    private static final String[] BOOK_EXTENSIONS = { ".epub", ".cbz", ".abz", ".zip" };

    private JSObject pendingOpenRequest = null;

    //--------------------------------------------------------------------------
    // plugin methods
    //--------------------------------------------------------------------------

    @PluginMethod
    public void importDocuments(final PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/epub+zip",
                "application/x-cbz",
                "application/vnd.comicbook+zip",
                "application/zip",
                "application/octet-stream" });
        startActivityForResult(call, intent, "openDocumentResult");
    }

    @PluginMethod
    public void importDirectory(final PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(call, intent, "openTreeResult");
    }

    @PluginMethod
    public void getPendingOpenRequest(final PluginCall call) {
        JSObject ret = new JSObject();
        if (pendingOpenRequest != null) {
            ret.put("request", pendingOpenRequest);
            pendingOpenRequest = null;
        }
        call.resolve(ret);
    }

    //--------------------------------------------------------------------------
    // activity results
    //--------------------------------------------------------------------------

    @ActivityCallback
    public void openDocumentResult(PluginCall call, ActivityResult result) {
        if ((result.getResultCode() != Activity.RESULT_OK) || (result.getData() == null)) {
            call.resolve(resultForImport(new ArrayList<String>(), new ArrayList<String>()));
            return;
        }
        List<String> imported = new ArrayList<String>();
        List<String> errors   = new ArrayList<String>();
        Intent data = result.getData();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                File f = copyUriToLibrary(data.getClipData().getItemAt(i).getUri(), errors);
                if (f != null) {
                    imported.add(f.getName());
                }
            }
        } else if (data.getData() != null) {
            File f = copyUriToLibrary(data.getData(), errors);
            if (f != null) {
                imported.add(f.getName());
            }
        }
        call.resolve(resultForImport(imported, errors));
    }

    @ActivityCallback
    public void openTreeResult(PluginCall call, ActivityResult result) {
        if ((result.getResultCode() != Activity.RESULT_OK) || (result.getData() == null)) {
            call.resolve(resultForImport(new ArrayList<String>(), new ArrayList<String>()));
            return;
        }
        // register the folder: keep a persisted read permission, the books are read in place
        Uri treeUri = result.getData().getData();
        List<String> errors = new ArrayList<String>();
        JSObject ret = resultForImport(new ArrayList<String>(), errors);
        try {
            getContext().getContentResolver().takePersistableUriPermission(
                    treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ret.put("folder", folderToJSON(treeUri));
        } catch (Exception e) {
            Log.w(TAG, "openTreeResult failed: uri=" + treeUri, e);
            errors.add("tree: " + e.getClass().getSimpleName());
            ret.put("errors", new JSArray(errors));
        }
        call.resolve(ret);
    }

    //--------------------------------------------------------------------------
    // registered folders
    //--------------------------------------------------------------------------

    @PluginMethod
    public void listFolders(final PluginCall call) {
        JSArray folders = new JSArray();
        for (Uri treeUri : SafScanner.getRegisteredFolders(getContext())) {
            folders.put(folderToJSON(treeUri));
        }
        JSObject ret = new JSObject();
        ret.put("folders", folders);
        call.resolve(ret);
    }

    @PluginMethod
    public void removeFolder(final PluginCall call) {
        String uri = call.getString("uri", "");
        try {
            getContext().getContentResolver().releasePersistableUriPermission(
                    Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            call.resolve();
        } catch (Exception e) {
            Log.w(TAG, "removeFolder failed: uri=" + uri, e);
            call.reject("cannot remove folder: " + e.getMessage());
        }
    }

    // {uri, name}: name is a readable label, e.g. "Download/books"
    private JSObject folderToJSON(Uri treeUri) {
        JSObject obj = new JSObject();
        obj.put("uri", treeUri.toString());
        String label = null;
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            int colon = documentId.indexOf(':');
            if ((colon >= 0) && (colon < documentId.length() - 1)) {
                label = documentId.substring(colon + 1);
            }
        } catch (Exception e) {
            // nop
        }
        if (label == null) {
            label = getDisplayName(DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, DocumentsContract.getTreeDocumentId(treeUri)));
        }
        obj.put("name", label);
        return obj;
    }

    //--------------------------------------------------------------------------
    // open with (called from MainActivity)
    //--------------------------------------------------------------------------

    public void handleOpenWithIntent(final Uri uri) {
        if (uri == null) {
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                List<String> errors = new ArrayList<String>();
                File f = copyUriToLibrary(uri, errors);
                JSObject request = new JSObject();
                request.put("name", (f != null) ? f.getName() : "");
                if (f != null) {
                    request.put("path", f.getAbsolutePath());
                }
                if (!errors.isEmpty()) {
                    request.put("errors", new JSArray(errors));
                }
                pendingOpenRequest = request;
                notifyListeners("openRequest", request);
            }
        }).start();
    }

    //--------------------------------------------------------------------------
    // helpers
    //--------------------------------------------------------------------------

    private File getLibraryDir() {
        File dir = new File(Storage.getPrimaryPath(getContext()), "minstrel");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private JSObject resultForImport(List<String> imported, List<String> errors) {
        JSObject ret = new JSObject();
        ret.put("imported", new JSArray(imported));
        if (!errors.isEmpty()) {
            ret.put("errors", new JSArray(errors));
        }
        ret.put("directory", getLibraryDir().getAbsolutePath());
        return ret;
    }

    private String getDisplayName(Uri uri) {
        try {
            ContentResolver resolver = getContext().getContentResolver();
            Cursor cursor = resolver.query(uri, null, null, null, null);
            if (cursor != null) {
                try {
                    if (cursor.moveToFirst()) {
                        int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if ((idx >= 0) && (!cursor.isNull(idx))) {
                            String name = cursor.getString(idx);
                            if ((name != null) && (!name.isEmpty())) {
                                return name;
                            }
                        }
                    }
                } finally {
                    cursor.close();
                }
            }
        } catch (Exception e) {
            // nop
        }
        String last = uri.getLastPathSegment();
        return (last != null) ? last : "book";
    }

    private File copyUriToLibrary(Uri uri, List<String> errors) {
        String name = "";
        try {
            name = getDisplayName(uri);
            name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            if (!hasBookExtension(name)) {
                errors.add(name + ": unsupported-extension");
                return null;
            }
            File dest = uniqueFile(getLibraryDir(), name);
            InputStream is = getContext().getContentResolver().openInputStream(uri);
            if (is == null) {
                errors.add(name + ": cannot-open-input-stream");
                return null;
            }
            OutputStream os = new FileOutputStream(dest);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            os.flush();
            os.close();
            is.close();
            return dest;
        } catch (Exception e) {
            Log.w(TAG, "copyUriToLibrary failed: uri=" + uri + " name=" + name, e);
            String kind = "exception";
            if (e instanceof java.io.FileNotFoundException) {
                kind = "file-not-found";
            } else if (e instanceof SecurityException) {
                kind = "security-denied";
            }
            errors.add(name + ": " + kind);
            return null;
        }
    }

    private boolean hasBookExtension(String name) {
        String lower = name.toLowerCase();
        for (String ext : BOOK_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) {
            return f;
        }
        int dot = name.lastIndexOf('.');
        String base = (dot > 0) ? name.substring(0, dot) : name;
        String ext  = (dot > 0) ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File candidate = new File(dir, base + "_" + i + ext);
            if (!candidate.exists()) {
                return candidate;
            }
        }
        return f;
    }
}