package com.github.naofum.minstrel.plugins.librarian;

import com.github.naofum.minstrel.plugins.commander.BookZip;

import org.json.JSONObject;

public interface FormatHandler {

    /** Sets thumbnail generation parameters. */
    void setThumbnailInfo(String thumbnailDirectoryPath, int thumbnailWidth, int thumbnailHeight);

    /** Adds the allowed (lowercased) extensions. */
    void addAllowedLowercasedExtensions(String[] allowedLowercasedExtensions);

    /** True iff the given lowercased file name can be parsed. */
    boolean isParsable(String lowercasedFilename);

    /**
     * Parses the given publication, generating metadata and a thumbnail.
     *
     * @param zip          the opened book
     * @param path         file path or SAF document URI, used as the publication path
     * @param name         file name
     * @param size         file size in bytes
     * @param lastModified modification time in milliseconds
     */
    Publication parseFile(BookZip zip, String path, String name, long size, long lastModified);

    /** Custom action (e.g. getSortedListOfAssets). */
    String customAction(BookZip zip, JSONObject parameters);
}
