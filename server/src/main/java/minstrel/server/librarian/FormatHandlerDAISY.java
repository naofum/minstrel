package minstrel.server.librarian;

import java.io.File;
import java.util.Locale;
import java.util.zip.ZipFile;

/**
 * DAISY 2.02 / DAISY 3 talking books packed in a ZIP (port of Android
 * {@code FormatHandlerDAISY}).
 *
 * Only the metadata is read here. The book is converted to an EPUB 3 structure
 * when it is opened (Unzipper "daisy" mode, see {@link DaisyBook}).
 */
public class FormatHandlerDAISY extends AbstractFormatHandler {

    public static final String DAISY_FORMAT = "daisy";

    @Override
    public boolean isParsable(String lowercasedFilename) {
        // "*.epub.zip", "*.abz.zip", "*.cbz.zip" belong to the other formats
        String n = lowercasedFilename.toLowerCase(Locale.ROOT);
        if (n.endsWith(".epub.zip") || n.endsWith(".abz.zip") || n.endsWith(".cbz.zip")) {
            return false;
        }
        return super.isParsable(lowercasedFilename);
    }

    public Publication parseFile(File file) {
        Publication p = new Publication();
        String name = file.getName();
        p.absolutePath = file.getPath();
        p.relativePath = name;
        p.id = Integer.toHexString(p.absolutePath.hashCode());
        p.size = file.length();
        p.title = "File " + name;

        Format format = new Format(DAISY_FORMAT);
        try (ZipFile zip = DaisyBook.openZip(file)) {
            DaisyBook book = DaisyBook.detect(zip);
            if (book != null) {
                int dot = name.lastIndexOf('.');
                String title = book.title.isEmpty() ? ((dot > 0) ? name.substring(0, dot) : name) : book.title;
                format.addMetadatum("title", title);
                format.addMetadatum("author", book.creator);
                format.addMetadatum("language", book.language);
                format.addMetadatum("narrator", book.narrator);
                format.addMetadatum("duration", book.totalTime);
                format.addMetadatum("daisyVersion", (book.version == 2) ? "2.02" : "3");
                format.addMetadatum("relativePathThumbnail", "");
                p.isValid = true;
            }
        } catch (Exception e) {
            p.isValid = false;
        }
        p.formats.add(format);
        return p;
    }
}
