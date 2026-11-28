package com.github.naofum.minstrel.plugins;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import android.net.Uri;

import com.github.naofum.minstrel.plugins.commander.BookZip;
import com.github.naofum.minstrel.plugins.librarian.FormatHandler;
import com.github.naofum.minstrel.plugins.librarian.SafScanner;
import com.github.naofum.minstrel.plugins.librarian.FormatHandlerABZ;
import com.github.naofum.minstrel.plugins.librarian.FormatHandlerCBZ;
import com.github.naofum.minstrel.plugins.librarian.FormatHandlerDAISY;
import com.github.naofum.minstrel.plugins.librarian.FormatHandlerEPUB;
import com.github.naofum.minstrel.plugins.librarian.JSONPrintable;
import com.github.naofum.minstrel.plugins.librarian.Publication;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

@CapacitorPlugin(name = "Librarian")
public class LibrarianPlugin extends Plugin {

    public static final String FORMAT_EPUB = "epub";
    public static final String FORMAT_ABZ  = "abz";
    public static final String FORMAT_CBZ  = "cbz";
    public static final String FORMAT_DAISY = "daisy";

    @PluginMethod
    public void librarian(final PluginCall call) {
        String mode = call.getString("mode", "");
        String path = call.getString("path", "");
        JSONObject parameters = parseOption(call.getString("args", "{}"));

        new Thread(new Runnable() {
            public void run() {
                try {
                    String result = handle(mode, path, parameters);
                    JSObject ret = new JSObject();
                    ret.put("value", result);
                    call.resolve(ret);
                } catch (Exception e) {
                    call.reject("Exception " + e);
                }
            }
        }).start();
    }

    private String handle(String mode, String path, JSONObject parameters) throws Exception {
        boolean entireVolume = parameters.optBoolean("entireVolume", false);
        String format = parameters.optString("format", FORMAT_EPUB);
        JSONObject formats = parameters.optJSONObject("formats");
        boolean ignoreHidden = parameters.optBoolean("ignoreHidden", true);
        JSONArray paths = parameters.optJSONArray("paths");
        boolean recursive = parameters.optBoolean("recursive", true);
        String thumbnailDirectory = parameters.optString("thumbnailDirectory", "");
        int thumbnailHeight = parameters.optInt("thumbnailHeight", 400);
        int thumbnailWidth = parameters.optInt("thumbnailWidth", 300);
        // known items from the previous scan: absolutePath -> {size, lastModified, mainFormat, thumbnail}
        JSONObject cache = parameters.optJSONObject("cache");
        List<String> reused = new ArrayList<String>();

        if (mode.equals("createThumbnailDirectory")) {
            ensureThumbnailDirectoryExist(thumbnailDirectory, false);
            return "";
        }
        if (mode.equals("emptyThumbnailDirectory")) {
            ensureThumbnailDirectoryExist(thumbnailDirectory, true);
            return "";
        }

        if (mode.equals("full") || mode.equals("single")) {
            ensureThumbnailDirectoryExist(thumbnailDirectory, false);
            List<Publication> publications = new ArrayList<Publication>();

            if (mode.equals("single")) {
                FormatHandler fh = getFormatHandler(format);
                if (fh != null) {
                    fh.setThumbnailInfo(thumbnailDirectory, thumbnailWidth, thumbnailHeight);
                    File f = new File(path);
                    if (f.isFile()) {
                        discoverSingleFile(f, fh, publications);
                    }
                }
            }

            if (mode.equals("full")) {
                // one handler per loaded format
                List<String> handlerFormats = new ArrayList<String>();
                List<FormatHandler> handlers = new ArrayList<FormatHandler>();
                if (formats != null) {
                    Iterator<String> iter = formats.keys();
                    while (iter.hasNext()) {
                        String f = iter.next();
                        String[] extensions = JSONArrayToStringArray(formats.optJSONArray(f));
                        FormatHandler fh = getFormatHandler(f);
                        if ((fh != null) && (extensions != null)) {
                            fh.addAllowedLowercasedExtensions(extensions);
                            fh.setThumbnailInfo(thumbnailDirectory, thumbnailWidth, thumbnailHeight);
                            handlerFormats.add(f);
                            handlers.add(fh);
                        }
                    }
                }

                // directories on the file system (e.g. the app library directory)
                String[] scanPaths = paths != null ? JSONArrayToStringArray(paths) : null;
                if (scanPaths != null) {
                    for (int i = 0; i < handlers.size(); i++) {
                        for (String sp : scanPaths) {
                            File dir = new File(sp);
                            if (dir.isDirectory()) {
                                discoverPublications(dir, handlerFormats.get(i), handlers.get(i), publications, recursive, ignoreHidden, cache, reused);
                            }
                        }
                    }
                }

                // folders registered through SAF: read the books in place
                if (parameters.optBoolean("includeFolders", false)) {
                    SafScanner scanner = new SafScanner(getContext(), handlerFormats, handlers, ignoreHidden, cache, publications, reused);
                    for (Uri treeUri : SafScanner.getRegisteredFolders(getContext())) {
                        scanner.scanTree(treeUri);
                    }
                }
            }

            finalizePublications(publications, thumbnailDirectory);
            String json = stringify(publications, "publications");
            if (mode.equals("full")) {
                // unchanged files: the caller reuses its stored item
                try {
                    JSONObject obj = new JSONObject(json);
                    obj.put("reused", new JSONArray(reused));
                    json = obj.toString();
                } catch (Exception e) {
                    // nop
                }
            }
            return json;
        }

        if (mode.equals("custom")) {
            FormatHandler fh = getFormatHandler(format);
            if (fh != null) {
                // path is a file path or a SAF document URI, read in place
                try (BookZip zip = BookZip.open(getContext(), path)) {
                    return fh.customAction(zip, parameters);
                }
            }
            return "";
        }

        return "";
    }

    private void discoverPublications(File dir, String format, FormatHandler fh, List<Publication> acc, boolean recursive, boolean ignoreHidden, JSONObject cache, List<String> reused) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (ignoreHidden && child.getName().startsWith(".")) {
                continue;
            }
            if (child.isDirectory()) {
                if (recursive) {
                    discoverPublications(child, format, fh, acc, recursive, ignoreHidden, cache, reused);
                }
            } else if (fh.isParsable(child.getName().toLowerCase())) {
                if (isUnchanged(child, format, cache)) {
                    reused.add(child.getAbsolutePath());
                } else {
                    discoverSingleFile(child, fh, acc);
                }
            }
        }
    }

    // true if the file has the same size and modification time as in the
    // previous scan and its thumbnail (if any) still exists => no need to re-parse it
    private boolean isUnchanged(File f, String format, JSONObject cache) {
        if (cache == null) {
            return false;
        }
        JSONObject known = cache.optJSONObject(f.getAbsolutePath());
        if (known == null) {
            return false;
        }
        long lastModified = known.optLong("lastModified", 0);
        if ((lastModified == 0) || (lastModified != f.lastModified())) {
            return false;
        }
        if (known.optLong("size", -1) != f.length()) {
            return false;
        }
        if (!format.equals(known.optString("mainFormat", ""))) {
            return false;
        }
        String thumbnail = known.optString("thumbnail", "");
        if ((!thumbnail.isEmpty()) && (!new File(thumbnail).isFile())) {
            return false;
        }
        return true;
    }

    private void discoverSingleFile(File f, FormatHandler fh, List<Publication> publications) {
        try (BookZip zip = BookZip.open(getContext(), f.getAbsolutePath())) {
            Publication p = fh.parseFile(zip, f.getAbsolutePath(), f.getName(), f.length(), f.lastModified());
            if (p.isValid()) {
                publications.add(p);
            }
        } catch (Exception e) {
            // not a readable ZIP: skip it
        }
    }

    private void finalizePublications(List<Publication> publications, String thumbnailDirectory) {
        for (Publication p : publications) {
            try {
                if (p.getFormats().isEmpty()) {
                    continue;
                }
                com.github.naofum.minstrel.plugins.librarian.Format defaultFormat = p.getFormats().get(0);
                String defaultFormatTitle = defaultFormat.getMetadatum("title");
                String relThumb = defaultFormat.getMetadatum("relativePathThumbnail");
                p.setMainFormat(defaultFormat.getName());
                if ((defaultFormatTitle != null) && (!defaultFormatTitle.equals(""))) {
                    p.setTitle(defaultFormatTitle);
                }
                if ((relThumb != null) && (!relThumb.equals(""))) {
                    p.setRelativePathThumbnail(relThumb);
                    p.setAbsolutePathThumbnail((new File(thumbnailDirectory, relThumb)).getAbsolutePath());
                }
            } catch (Exception e) {
                // nop
            }
        }
    }

    private FormatHandler getFormatHandler(String format) {
        if (FORMAT_ABZ.equals(format)) {
            return new FormatHandlerABZ();
        }
        if (FORMAT_CBZ.equals(format)) {
            return new FormatHandlerCBZ();
        }
        if (FORMAT_EPUB.equals(format)) {
            return new FormatHandlerEPUB();
        }
        if (FORMAT_DAISY.equals(format)) {
            return new FormatHandlerDAISY();
        }
        return null;
    }

    private boolean ensureThumbnailDirectoryExist(String pathThumbnailDirectory, boolean delete) {
        try {
            File thumbnailDirectory = new File(pathThumbnailDirectory);

            if ((delete) && (thumbnailDirectory.exists())) {
                String[] thumbnailFileNames = thumbnailDirectory.list();
                if (thumbnailFileNames != null) {
                    for (String thumbnailFileName : thumbnailFileNames) {
                        new File(thumbnailDirectory, thumbnailFileName).delete();
                    }
                }
                final File to = new File(thumbnailDirectory.getAbsolutePath() + System.currentTimeMillis());
                thumbnailDirectory.renameTo(to);
                to.delete();
                thumbnailDirectory = null;
            }

            if (!thumbnailDirectory.exists()) {
                thumbnailDirectory = new File(pathThumbnailDirectory);
                thumbnailDirectory.mkdirs();
            }

            File nomediaFile = new File(thumbnailDirectory, ".nomedia");
            if (!nomediaFile.exists()) {
                nomediaFile.createNewFile();
            }

            return true;
        } catch (Exception e) {
            // nop
        }
        return false;
    }

    public static String stringify(List<?> items, String mainKey) {
        JSONObject obj = new JSONObject();
        try {
            JSONObject main = new JSONObject();
            JSONArray  arr  = new JSONArray();
            for (Object item : items) {
                JSONPrintable jItem = (JSONPrintable)item;
                arr.put(jItem.toJSONObject());
            }
            main.put("items", arr);
            obj.put(mainKey, main);
        } catch (Exception e) {
            // nop
        }
        return obj.toString();
    }

    private String[] JSONArrayToStringArray(JSONArray array) {
        if (array == null) {
            return null;
        }
        if (array.length() < 1) {
            return null;
        }
        String[] ret = new String[array.length()];
        for (int i = 0; i < array.length(); i++) {
            ret[i] = array.optString(i, "");
        }
        return ret;
    }

    private JSONObject parseOption(String option) {
        try {
            return new JSONObject(option == null ? "{}" : option);
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}