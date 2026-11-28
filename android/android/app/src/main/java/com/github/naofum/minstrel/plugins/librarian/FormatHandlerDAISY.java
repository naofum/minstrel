package com.github.naofum.minstrel.plugins.librarian;

import com.github.naofum.minstrel.plugins.commander.BookZip;

import java.util.Locale;

/**
 * DAISY 2.02 / DAISY 3 talking books packed in a ZIP (".zip").
 *
 * Only the metadata is read here (title, author, language, duration). The
 * book is converted to an EPUB 3 structure when it is opened (Unzipper "daisy"
 * mode, see {@link DaisyBook}), and read with the EPUB reader.
 */
public class FormatHandlerDAISY extends FormatHandlerAbstractZIP {

    public static final String DAISY_FORMAT = "daisy";

    public FormatHandlerDAISY() {
        super();
        this.setFormatName(DAISY_FORMAT);
    }

    @Override
    public boolean isParsable(String lowercasedFilename) {
        // "*.epub.zip", "*.abz.zip", "*.cbz.zip" belong to the other formats
        String n = lowercasedFilename.toLowerCase(Locale.ROOT);
        if (n.endsWith(".epub.zip") || n.endsWith(".abz.zip") || n.endsWith(".cbz.zip")) {
            return false;
        }
        return super.isParsable(lowercasedFilename);
    }

    public Publication parseFile(BookZip zip, String path, String name, long size, long lastModified) {
        Publication p = this.newPublication(path, name, size, lastModified);
        Format format = new Format(DAISY_FORMAT);
        DaisyBook book = DaisyBook.detect(zip);
        if (book != null) {
            String title = book.title.isEmpty() ? stripExtension(name) : book.title;
            format.addMetadatum("title", title);
            format.addMetadatum("author", book.creator);
            format.addMetadatum("language", book.language);
            format.addMetadatum("narrator", book.narrator);
            format.addMetadatum("duration", book.totalTime);
            format.addMetadatum("daisyVersion", (book.version == 2) ? "2.02" : "3");
            format.addMetadatum("relativePathThumbnail", "");
            p.isValid(true);
        }
        p.addFormat(format);
        return p;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }
}
