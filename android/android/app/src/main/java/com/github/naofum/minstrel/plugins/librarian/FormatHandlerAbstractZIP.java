package com.github.naofum.minstrel.plugins.librarian;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.github.naofum.minstrel.plugins.commander.BookZip;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

public abstract class FormatHandlerAbstractZIP implements FormatHandler {

    public static final Pattern PATTERN_AUTHOR       = Pattern.compile("author:(.*)");
    public static final Pattern PATTERN_COVER        = Pattern.compile("cover:(.*)");
    public static final Pattern PATTERN_DURATION     = Pattern.compile("duration:(.*)");
    public static final Pattern PATTERN_LANGUAGE     = Pattern.compile("language:(.*)");
    public static final Pattern PATTERN_NARRATOR     = Pattern.compile("narrator:(.*)");
    public static final Pattern PATTERN_PLAYLIST     = Pattern.compile("playlist:(.*)");
    public static final Pattern PATTERN_SERIES       = Pattern.compile("series:(.*)");
    public static final Pattern PATTERN_SERIES_INDEX = Pattern.compile("seriesindex:(.*)");
    public static final Pattern PATTERN_TITLE        = Pattern.compile("title:(.*)");
    // read in chunks of 4 KB
    protected static final int   BUFFER_SIZE          = 4096;
    // text entries (metadata, playlists) larger than this are ignored
    protected static final int   MAX_TEXT_ENTRY_SIZE  = 4 * 1024 * 1024;

    protected String thumbnailDirectoryPath;
    protected int    thumbnailWidth;
    protected int    thumbnailHeight;
    private String[] allowedLowercasedExtensions;
    private String   formatName;

    public FormatHandlerAbstractZIP() {
        this.allowedLowercasedExtensions = null;
    }

    public void addAllowedLowercasedExtensions(String[] allowedLowercasedExtensions) {
        this.allowedLowercasedExtensions = allowedLowercasedExtensions;
    }

    public void setThumbnailInfo(String thumbnailDirectoryPath, int thumbnailWidth, int thumbnailHeight) {
        this.thumbnailDirectoryPath = thumbnailDirectoryPath;
        this.thumbnailWidth         = thumbnailWidth;
        this.thumbnailHeight        = thumbnailHeight;
    }

    public String getFormatName() { return this.formatName; }
    protected void setFormatName(String formatName) { this.formatName = formatName; }

    public boolean isParsable(String lowercasedFilename) {
        if (this.allowedLowercasedExtensions == null) {
            return true;
        }
        return fileHasAllowedExtension(lowercasedFilename, this.allowedLowercasedExtensions);
    }

    // fields common to all formats; the id is derived from the path (file path or document URI)
    protected Publication newPublication(String path, String name, long size, long lastModified) {
        Publication p = new Publication();
        p.setAbsolutePath(path);
        p.setRelativePath(name);
        p.setID(Integer.toHexString(path.hashCode()));
        p.setSize(size);
        p.setLastModified(lastModified);
        p.setTitle("File " + name);
        return p;
    }

    public String customAction(BookZip zip, JSONObject parameters) {
        return "";
    }

    // get the content of a given entry as a string
    protected String getZipEntryText(BookZip zip, ZipArchiveEntry ze) {
        if ((ze == null) || (ze.getSize() > MAX_TEXT_ENTRY_SIZE)) {
            return "";
        }
        try {
            InputStream is = zip.getInputStream(ze);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[BUFFER_SIZE];
                int n;
                while ((n = is.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_TEXT_ENTRY_SIZE) {
                        return "";
                    }
                }
                return out.toString("UTF-8");
            } finally {
                is.close();
            }
        } catch (Exception e) {
            return "";
        }
    }

    protected boolean fileHasAllowedExtension(String lower, String[] array) {
        for (String ext : array) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    protected List<ZipAsset> getSortedListOfAssets(BookZip zip, String[] allowedExtensions) {
        List<ZipAsset> assets = new ArrayList<ZipAsset>();
        for (ZipArchiveEntry ze : zip.entries()) {
            String name = ze.getName();
            if (this.fileHasAllowedExtension(name.toLowerCase(), allowedExtensions)) {
                assets.add(new ZipAsset(name, null));
            }
        }
        Collections.sort(assets);
        return assets;
    }

    // create a thumbnail image from the given cover image
    protected void extractCover(BookZip zip, Format format, String publicationID) {
        String destinationName = publicationID + "." + format.getName() + ".png";
        String entryName       = format.getMetadatum("internalPathCover");

        if ((entryName == null) || (entryName.equals(""))) {
            format.addMetadatum("relativePathThumbnail", "");
            return;
        }

        try {
            ZipArchiveEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                format.addMetadatum("relativePathThumbnail", "");
                return;
            }

            File destFile          = new File(this.thumbnailDirectoryPath, "orig-" + destinationName);
            String destinationPath = destFile.getAbsolutePath();

            BufferedInputStream is = new BufferedInputStream(zip.getInputStream(entry));
            int numberOfBytesRead;
            byte data[] = new byte[BUFFER_SIZE];

            FileOutputStream fos      = new FileOutputStream(destFile);
            BufferedOutputStream dest = new BufferedOutputStream(fos, BUFFER_SIZE);

            while ((numberOfBytesRead = is.read(data, 0, BUFFER_SIZE)) > -1) {
                dest.write(data, 0, numberOfBytesRead);
            }
            dest.flush();
            dest.close();
            is.close();
            fos.close();

            // create thumbnail
            FileInputStream fis = new FileInputStream(destinationPath);
            Bitmap imageBitmap  = BitmapFactory.decodeStream(fis);
            if (imageBitmap != null) {
                imageBitmap = Bitmap.createScaledBitmap(imageBitmap, this.thumbnailWidth, this.thumbnailHeight, false);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                imageBitmap.compress(Bitmap.CompressFormat.PNG, 100, baos);
                byte[] imageData = baos.toByteArray();

                // write thumbnail to file
                File destFile2          = new File(this.thumbnailDirectoryPath, destinationName);
                FileOutputStream fos2   = new FileOutputStream(destFile2);
                fos2.write(imageData, 0, imageData.length);
                fos2.flush();
                fos2.close();
                baos.close();

                // set relativePathThumbnail
                format.addMetadatum("relativePathThumbnail", destinationName);
            }
            fis.close();

            // delete original cover
            destFile.delete();

        } catch (Exception e) {
            // nop
        }
    }

    // parse metadata file in "key: value" lines format
    protected boolean parseMetadataFile(BookZip zip, ZipArchiveEntry ze, Format format) {
        try {
            String   name     = ze.getName();
            String   metadata = getZipEntryText(zip, ze);
            Matcher  matcher;

            matcher = PATTERN_TITLE.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("title", matcher.group(1).trim());
            }
            matcher = PATTERN_LANGUAGE.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("language", matcher.group(1).trim());
            }
            matcher = PATTERN_AUTHOR.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("author", matcher.group(1).trim());
            }
            matcher = PATTERN_NARRATOR.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("narrator", matcher.group(1).trim());
            }
            matcher = PATTERN_DURATION.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("duration", matcher.group(1).trim());
            }
            matcher = PATTERN_SERIES.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("series", matcher.group(1).trim());
            }
            matcher = PATTERN_SERIES_INDEX.matcher(metadata);
            if (matcher.find()) {
                format.addMetadatum("seriesIndex", matcher.group(1).trim());
            }
            matcher = PATTERN_PLAYLIST.matcher(metadata);
            if (matcher.find()) {
                File w = new File(new File(name).getParent(), matcher.group(1).trim());
                format.addMetadatum("internalPathPlaylist", w.getAbsolutePath().substring(1));
            }
            matcher = PATTERN_COVER.matcher(metadata);
            if (matcher.find()) {
                File w = new File(new File(name).getParent(), matcher.group(1).trim());
                format.addMetadatum("internalPathCover", w.getAbsolutePath().substring(1));
            }

            return true;
        } catch (Exception e) {
            // nop
            return false;
        }
    }
}
