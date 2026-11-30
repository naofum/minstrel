package minstrel.server.librarian;




import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

/**
 * DAISY 2.02 and DAISY 3 (ANSI/NISO Z39.86) talking books in a ZIP
 * (port of the Android DaisyBook: java.util.zip and StAX, no dependencies).
 *
 * {@link #detect} recognizes the book and reads its metadata (for the library
 * scan). {@link #convert} writes, next to the extracted files, an EPUB 3
 * structure (container.xml, OPF, nav, XHTML content documents and SMIL 3.0
 * Media Overlays) so that the EPUB reader can open the book unchanged:
 *
 * - DAISY 2.02, full text: the content documents are re-encoded to UTF-8 and
 *   the SMIL 1.0 files are converted to one Media Overlay per document.
 * - DAISY 2.02, audio only (text pointing to ncc.html): one XHTML chapter per
 *   SMIL file, holding the headings of the NCC.
 * - DAISY 3: the DTBook documents are converted to XHTML, the SMIL files to
 *   Media Overlays; a text-only DAISY 3 becomes a text-only EPUB (TTS).
 *
 * Text files are decoded with the encoding they declare, else UTF-8 when valid,
 * else CP932 (most Japanese DAISY 2.02 books are Shift_JIS).
 */
public final class DaisyBook {

    private static final String TAG = "DaisyBook";

    public static final String OPF_NAME       = "minstrel_daisy.opf";
    private static final String NAV_NAME      = "minstrel_nav.xhtml";
    private static final String CHAPTER_PREFIX = "minstrel_c";
    private static final String SMIL_PREFIX   = "minstrel_s";

    private static final String[] AUDIO_EXTENSIONS = { ".mp3", ".mp4", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".mp2", ".mpg" };

    private final ZipFile zip;
    private final Map<String, String> lowerNames = new HashMap<String, String>(); // lowercased entry name -> entry name

    public final int version;       // 2 or 3
    private final String mainPath;  // ncc.html (2.02) or the package file (3)
    private final String base;      // directory of mainPath, "" or ending with '/'

    public String title      = "";
    public String creator    = "";
    public String language   = "";
    public String identifier = "";
    public String narrator   = "";
    public String totalTime  = "";  // H:MM:SS, may be empty

    private DaisyBook(ZipFile zip, int version, String mainPath) {
        this.zip      = zip;
        this.version  = version;
        this.mainPath = mainPath;
        this.base     = dirOf(mainPath);
        for (ZipEntry e : Collections.list(zip.entries())) {
            this.lowerNames.put(e.getName().toLowerCase(Locale.ROOT), e.getName());
        }
    }

    // =========================================================================
    // detection and metadata
    // =========================================================================

    /** Open a ZIP whose entry names are UTF-8, else CP932 (Japanese DAISY books). */
    public static ZipFile openZip(java.io.File f) throws java.io.IOException {
        try {
            return new ZipFile(f, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return new ZipFile(f, cp932());
        }
    }

    /** The DAISY book in this ZIP with its metadata, or null if it is not a DAISY book. */
    public static DaisyBook detect(ZipFile zip) {
        String ncc = null;
        List<String> opfs = new ArrayList<String>();
        for (ZipEntry e : Collections.list(zip.entries())) {
            if (e.isDirectory()) {
                continue;
            }
            String name  = e.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            String file  = lower.substring(lower.lastIndexOf('/') + 1);
            if ((file.equals("mimetype")) && (lower.equals("mimetype"))) {
                // an EPUB
                return null;
            }
            if ((file.equals("ncc.html")) || (file.equals("ncc.htm"))) {
                if ((ncc == null) || (name.length() < ncc.length())) {
                    ncc = name;
                }
            } else if (file.endsWith(".opf")) {
                opfs.add(name);
            }
        }
        try {
            if (ncc != null) {
                DaisyBook book = new DaisyBook(zip, 2, ncc);
                book.readNccMetadata();
                return book;
            }
            for (String opf : opfs) {
                String text = decode(readBytes(zip, zip.getEntry(opf)));
                if ((text.contains("oeb-package")) || (text.contains("x-dtbook")) || (text.contains("Z39.86")) || (text.contains("dtb:"))) {
                    DaisyBook book = new DaisyBook(zip, 3, opf);
                    book.readOpfMetadata(text);
                    return book;
                }
            }
        } catch (Exception e) {
            System.err.println(TAG + ": " + "cannot read DAISY metadata" + ": " + e);
        }
        return null;
    }

    private void readNccMetadata() throws Exception {
        String ncc = readText(this.mainPath);
        Map<String, String> meta = new HashMap<String, String>();
        Matcher m = Pattern.compile("<meta\\b([^>]*)>", Pattern.CASE_INSENSITIVE).matcher(ncc);
        while (m.find()) {
            Map<String, String> a = attributes(m.group(1));
            String name = a.get("name");
            if ((name != null) && (a.get("content") != null)) {
                meta.put(name.toLowerCase(Locale.ROOT), unescape(a.get("content")).trim());
            }
        }
        this.title      = nonNull(meta.get("dc:title"));
        this.creator    = nonNull(meta.get("dc:creator"));
        this.language   = nonNull(meta.get("dc:language"));
        this.identifier = nonNull(meta.get("dc:identifier"));
        this.narrator   = nonNull(meta.get("ncc:narrator"));
        this.totalTime  = clockString(parseClock(meta.get("ncc:totaltime")));
        if (this.title.isEmpty()) {
            Matcher t = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(ncc);
            if (t.find()) {
                this.title = stripTags(t.group(1)).trim();
            }
        }
    }

    private void readOpfMetadata(String opf) {
        this.title      = firstElementText(opf, "Title");
        this.creator    = firstElementText(opf, "Creator");
        this.language   = firstElementText(opf, "Language");
        this.identifier = firstElementText(opf, "Identifier");
        Matcher m = Pattern.compile("<meta\\b([^>]*)>", Pattern.CASE_INSENSITIVE).matcher(opf);
        while (m.find()) {
            Map<String, String> a = attributes(m.group(1));
            if ("dtb:totalTime".equalsIgnoreCase(nonNull(a.get("name")))) {
                double s = parseClock(a.get("content"));
                this.totalTime = (s > 0) ? clockString(s) : "";
            } else if ("dtb:narrator".equalsIgnoreCase(nonNull(a.get("name")))) {
                this.narrator = unescape(nonNull(a.get("content")));
            }
        }
    }

    // =========================================================================
    // conversion to EPUB 3
    // =========================================================================

    private static final class Clip {
        String audio;   // zip path
        double begin;
        double end;     // -1: until the end of the file
    }

    private static final class Par {
        String smil;     // zip path of the source SMIL
        String doc;      // zip path of the text document
        String frag;     // fragment in doc
        String type;     // epub:type when skippable (page number, note...), else null
        List<Clip> clips = new ArrayList<Clip>();
    }

    private static final class NavItem {
        int level;
        String label;
        String target;   // zip path (#fragment) of the target, may be null
    }

    /** Write the EPUB 3 structure into dstRoot (the directory the ZIP is extracted to). */
    public void convert(File dstRoot) throws Exception {
        if (this.version == 2) {
            convertDaisy2(dstRoot);
        } else {
            convertDaisy3(dstRoot);
        }
        // stylesheets in UTF-8 (the reader reads them as UTF-8)
        for (ZipEntry e : Collections.list(this.zip.entries())) {
            if (!e.isDirectory() && e.getName().toLowerCase(Locale.ROOT).endsWith(".css")) {
                String css = decode(readBytes(this.zip, e));
                css = css.replaceFirst("(?i)@charset\\s+[\"'][^\"']*[\"']\\s*;?", "@charset \"UTF-8\";");
                writeFile(dstRoot, e.getName(), css);
            }
        }
        writeFile(dstRoot, "META-INF/container.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
              + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
              + "<rootfiles><rootfile full-path=\"" + escapeAttr(this.base + OPF_NAME) + "\" media-type=\"application/oebps-package+xml\"/></rootfiles>\n"
              + "</container>\n");
    }

    // ---- DAISY 2.02 -----------------------------------------------------------

    private void convertDaisy2(File dstRoot) throws Exception {
        String ncc = readText(this.mainPath);

        // NCC items with an id: headings (navigation) and other elements (text of audio-only books)
        Map<String, String[]> nccItems = new HashMap<String, String[]>(); // id -> { tag, text, class }
        List<String[]> headings = new ArrayList<String[]>();              // { level, text, smil#frag }
        List<String> smilOrder = new ArrayList<String>();
        Matcher m = Pattern.compile("<(h[1-6]|span|div|p)\\b([^>]*)>(.*?)</\\1\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(ncc);
        while (m.find()) {
            String tag = m.group(1).toLowerCase(Locale.ROOT);
            Map<String, String> a = attributes(m.group(2));
            String inner = m.group(3);
            String text = unescape(stripTags(inner)).replaceAll("\\s+", " ").trim();
            String id = a.get("id");
            if (id != null) {
                nccItems.put(id, new String[]{ tag, text, nonNull(a.get("class")) });
            }
            Matcher h = Pattern.compile("<a\\b([^>]*)>", Pattern.CASE_INSENSITIVE).matcher(inner);
            String href = h.find() ? attributes(h.group(1)).get("href") : null;
            if (href != null) {
                String target = resolve(this.base, href);
                String smil = stripFragment(target);
                if (smil.toLowerCase(Locale.ROOT).endsWith(".smil") && !smilOrder.contains(smil)) {
                    smilOrder.add(smil);
                }
                if (tag.startsWith("h")) {
                    headings.add(new String[]{ tag.substring(1), text, target });
                }
            }
        }

        // SMIL files: pars, and the target of every id (for the navigation)
        List<Par> pars = new ArrayList<Par>();
        Map<String, String[]> idTargets = new HashMap<String, String[]>(); // smil#id -> { doc, frag }
        for (String smil : smilOrder) {
            String text = readTextOrNull(smil);
            if (text != null) {
                parseSmil(smil, text, pars, idTargets, false);
            }
        }

        boolean audioOnly = true;
        for (Par p : pars) {
            if (!sameFile(p.doc, this.mainPath)) {
                audioOnly = false;
                break;
            }
        }

        // documents of the spine and their pars
        LinkedHashMap<String, List<Par>> docs = new LinkedHashMap<String, List<Par>>();
        Map<String, String> docTitles = new HashMap<String, String>();
        if (audioOnly) {
            // one chapter per SMIL file, with the NCC text of its fragments
            int n = 0;
            Map<String, String> chapterOfSmil = new HashMap<String, String>();
            for (String smil : smilOrder) {
                List<Par> list = new ArrayList<Par>();
                for (Par p : pars) {
                    if (p.smil.equals(smil)) {
                        list.add(p);
                    }
                }
                if (list.isEmpty()) {
                    continue;
                }
                n++;
                String chapter = this.base + CHAPTER_PREFIX + String.format(Locale.ROOT, "%04d", n) + ".xhtml";
                chapterOfSmil.put(smil, chapter);
                StringBuilder body = new StringBuilder();
                LinkedHashSet<String> used = new LinkedHashSet<String>();
                String chapterTitle = null;
                for (Par p : list) {
                    String frag = (p.frag == null) ? "" : p.frag;
                    String id = frag;
                    int k = 1;
                    while (id.isEmpty() || used.contains(id)) {
                        id = (frag.isEmpty() ? "par" : frag) + "_" + (k++);
                    }
                    used.add(id);
                    String[] item = nccItems.get(frag);
                    String tag = ((item != null) && item[0].startsWith("h")) ? item[0] : "p";
                    String text = (item != null) ? item[1] : "";
                    if ((chapterTitle == null) && !text.isEmpty()) {
                        chapterTitle = text;
                    }
                    if ((p.type == null) && (item != null)) {
                        p.type = daisy2ClassType(item[2]);
                    }
                    body.append('<').append(tag).append(" id=\"").append(escapeAttr(id)).append('"')
                        .append((p.type != null) ? (" epub:type=\"" + p.type + "\"") : "").append('>')
                        .append(escapeText(text)).append("</").append(tag).append(">\n");
                    p.doc  = chapter;
                    p.frag = id;
                }
                docTitles.put(chapter, (chapterTitle != null) ? chapterTitle : this.title);
                writeFile(dstRoot, chapter, xhtml(nonNull(docTitles.get(chapter)), body.toString()));
                docs.put(chapter, list);
            }
            // navigation targets point to the chapters
            for (Map.Entry<String, String[]> e : idTargets.entrySet()) {
                String smil = stripFragment(e.getKey());
                String chapter = chapterOfSmil.get(smil);
                if (chapter != null) {
                    e.getValue()[0] = chapter;
                }
            }
        } else {
            // full text: re-encode the content documents to UTF-8
            for (Par p : pars) {
                if (sameFile(p.doc, this.mainPath)) {
                    continue; // e.g. the title read from the NCC
                }
                List<Par> list = docs.get(p.doc);
                if (list == null) {
                    list = new ArrayList<Par>();
                    docs.put(p.doc, list);
                }
                list.add(p);
            }
            for (String doc : docs.keySet()) {
                String text = readTextOrNull(doc);
                if (text != null) {
                    writeFile(dstRoot, doc, toUtf8Markup(text));
                    markDaisy2Classes(text, docs.get(doc));
                }
            }
        }

        // navigation from the NCC headings
        List<NavItem> nav = new ArrayList<NavItem>();
        for (String[] h : headings) {
            NavItem item = new NavItem();
            item.level  = Integer.parseInt(h[0]);
            item.label  = h[1];
            String[] t  = idTargets.get(h[2]);
            item.target = (t != null) ? (t[0] + ((t[1] != null) ? ("#" + t[1]) : "")) : null;
            nav.add(item);
        }
        writePackage(dstRoot, docs, docTitles, nav);
    }

    // ---- DAISY 3 ------------------------------------------------------------------

    private void convertDaisy3(File dstRoot) throws Exception {
        String opf = readText(this.mainPath);
        Map<String, String[]> manifest = new LinkedHashMap<String, String[]>(); // id -> { zip path, media-type }
        Matcher m = Pattern.compile("<item\\b([^>]*)>", Pattern.CASE_INSENSITIVE).matcher(opf);
        while (m.find()) {
            Map<String, String> a = attributes(m.group(1));
            if ((a.get("id") != null) && (a.get("href") != null)) {
                manifest.put(a.get("id"), new String[]{ resolve(this.base, a.get("href")), nonNull(a.get("media-type")) });
            }
        }
        List<String> spineSmils = new ArrayList<String>();
        m = Pattern.compile("<itemref\\b([^>]*)>", Pattern.CASE_INSENSITIVE).matcher(opf);
        while (m.find()) {
            String[] item = manifest.get(attributes(m.group(1)).get("idref"));
            if (item != null) {
                spineSmils.add(item[0]);
            }
        }

        List<Par> pars = new ArrayList<Par>();
        Map<String, String[]> idTargets = new HashMap<String, String[]>();
        for (String smil : spineSmils) {
            String text = readTextOrNull(smil);
            if (text != null) {
                parseSmil(smil, text, pars, idTargets, true);
            }
        }

        // DTBook documents in reading order
        LinkedHashMap<String, String> converted = new LinkedHashMap<String, String>(); // dtbook -> xhtml
        for (Par p : pars) {
            if ((p.doc != null) && !converted.containsKey(p.doc)) {
                converted.put(p.doc, xhtmlNameFor(p.doc));
            }
        }
        if (converted.isEmpty()) {
            for (String[] item : manifest.values()) {
                if (item[1].contains("dtbook")) {
                    converted.put(item[0], xhtmlNameFor(item[0]));
                }
            }
        }
        LinkedHashMap<String, List<Par>> docs = new LinkedHashMap<String, List<Par>>();
        Map<String, String> docTitles = new HashMap<String, String>();
        for (Map.Entry<String, String> e : converted.entrySet()) {
            String text = readTextOrNull(e.getKey());
            if (text == null) {
                continue;
            }
            String[] titleOut = new String[1];
            String out = dtbookToXhtml(text, titleOut);
            writeFile(dstRoot, e.getValue(), out);
            docTitles.put(e.getValue(), (titleOut[0] != null) ? titleOut[0] : this.title);
            List<Par> list = new ArrayList<Par>();
            for (Par p : pars) {
                if (e.getKey().equals(p.doc) && !p.clips.isEmpty()) {
                    p.doc = e.getValue();
                    list.add(p);
                }
            }
            docs.put(e.getValue(), list);
        }
        for (String[] t : idTargets.values()) {
            if ((t[0] != null) && converted.containsKey(t[0])) {
                t[0] = converted.get(t[0]);
            }
        }

        // navigation from the NCX
        List<NavItem> nav = new ArrayList<NavItem>();
        for (String[] item : manifest.values()) {
            if (item[1].contains("ncx") || item[0].toLowerCase(Locale.ROOT).endsWith(".ncx")) {
                String ncx = readTextOrNull(item[0]);
                if (ncx != null) {
                    parseNcx(ncx, dirOf(item[0]), idTargets, converted, nav);
                }
                break;
            }
        }
        writePackage(dstRoot, docs, docTitles, nav);
    }

    private static String xhtmlNameFor(String dtbook) {
        int dot = dtbook.lastIndexOf('.');
        int slash = dtbook.lastIndexOf('/');
        return ((dot > slash) ? dtbook.substring(0, dot) : dtbook) + ".xhtml";
    }

    private void parseNcx(String ncx, String dir, Map<String, String[]> idTargets, Map<String, String> converted, List<NavItem> nav) {
        try {
            XMLStreamReader parser = newReader(ncx);
            int depth = 0;
            boolean inNavMap = false;
            boolean inLabel = false;
            NavItem current = null;
            StringBuilder label = new StringBuilder();
            while (parser.hasNext()) {
                int event = parser.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String name = parser.getLocalName();
                    if ("navMap".equals(name)) {
                        inNavMap = true;
                    } else if (inNavMap && "navPoint".equals(name)) {
                        depth++;
                        current = new NavItem();
                        current.level = depth;
                        label.setLength(0);
                        nav.add(current);
                    } else if (inNavMap && "navLabel".equals(name)) {
                        inLabel = true;
                    } else if (inNavMap && "content".equals(name) && (current != null)) {
                        String src = parser.getAttributeValue(null, "src");
                        if (src != null) {
                            String target = resolve(dir, src);
                            String[] t = idTargets.get(target);
                            if (t != null) {
                                current.target = t[0] + ((t[1] != null) ? ("#" + t[1]) : "");
                            } else if (converted.containsKey(stripFragment(target))) {
                                String frag = fragmentOf(target);
                                current.target = converted.get(stripFragment(target)) + ((frag != null) ? ("#" + frag) : "");
                            }
                        }
                    }
                } else if ((event == XMLStreamConstants.CHARACTERS) || (event == XMLStreamConstants.CDATA)) {
                    if (inLabel && (current != null) && (current.label == null)) {
                        label.append(parser.getText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    String name = parser.getLocalName();
                    if ("navLabel".equals(name)) {
                        inLabel = false;
                        if ((current != null) && (current.label == null)) {
                            current.label = label.toString().replaceAll("\\s+", " ").trim();
                        }
                    } else if ("navPoint".equals(name)) {
                        depth--;
                    } else if ("navMap".equals(name)) {
                        inNavMap = false;
                    }
                }
            }
        } catch (Exception e) {
            System.err.println(TAG + ": cannot parse the NCX: " + e);
        }
    }

    // ---- SMIL (1.0 and DAISY 3) -------------------------------------------------

    private static final Pattern PAR      = Pattern.compile("<par\\b([^>]*)>(.*?)</par\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TEXT_TAG = Pattern.compile("<text\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUDIO    = Pattern.compile("<audio\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_ID   = Pattern.compile("\\bid\\s*=\\s*(\"([^\"]*)\"|'([^']*)')");

    private void parseSmil(String smil, String text, List<Par> pars, Map<String, String[]> idTargets, boolean daisy3) {
        String dir = dirOf(smil);
        List<int[]> parRanges = new ArrayList<int[]>();     // { start, end } of each <par> in the SMIL text
        List<String[]> textTargets = new ArrayList<String[]>();

        Map<Integer, String> parTypes = skippableParTypes(text);
        Matcher pm = PAR.matcher(text);
        while (pm.find()) {
            String body = pm.group(2);
            Matcher tm = TEXT_TAG.matcher(body);
            if (!tm.find()) {
                continue;
            }
            Map<String, String> ta = attributes(tm.group(1));
            String src = ta.get("src");
            if (src == null) {
                continue;
            }
            String target = resolve(dir, src);
            Par p = new Par();
            p.smil = smil;
            p.doc  = stripFragment(target);
            p.frag = fragmentOf(target);
            p.type = parTypes.get(pm.start());
            Matcher am = AUDIO.matcher(body);
            while (am.find()) {
                Map<String, String> a = attributes(am.group(1));
                String asrc = a.get("src");
                if (asrc == null) {
                    continue;
                }
                double b = parseClock(daisy3 ? a.get("clipBegin") : firstNonNull(a.get("clip-begin"), a.get("clipBegin")));
                double e = parseClock(daisy3 ? a.get("clipEnd")   : firstNonNull(a.get("clip-end"),   a.get("clipEnd")));
                String audio = resolve(dir, asrc);
                Clip last = p.clips.isEmpty() ? null : p.clips.get(p.clips.size() - 1);
                if ((last != null) && last.audio.equals(audio) && (b >= last.begin)) {
                    // the same file continues: one clip per par
                    last.end = Math.max(last.end, e);
                } else {
                    Clip c = new Clip();
                    c.audio = audio;
                    c.begin = Math.max(0, b);
                    c.end   = e;
                    p.clips.add(c);
                }
            }
            pars.add(p);
            parRanges.add(new int[]{ pm.start(), pm.end() });
            textTargets.add(new String[]{ p.doc, p.frag });
        }

        // any id of the SMIL (par, text, seq...) -> the text of the <par> containing or following it;
        // the arrays are shared, so that audio-only books can redirect them to the generated chapters
        Matcher im = ANY_ID.matcher(text);
        int t = 0;
        while (im.find()) {
            while ((t < parRanges.size()) && (parRanges.get(t)[1] <= im.start())) {
                t++;
            }
            if (t >= parRanges.size()) {
                break;
            }
            String id = (im.group(2) != null) ? im.group(2) : im.group(3);
            idTargets.put(smil + "#" + id, textTargets.get(t));
        }
    }

    // ---- skippable structures (page numbers, notes...) ---------------------------------

    private static final Pattern SMIL_TAG    = Pattern.compile("<(/?)(seq|par|text)\\b([^>]*?)(/?)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOM_TEST = Pattern.compile("<customTest\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern START_TAG   = Pattern.compile("<[A-Za-z][\\w:.\\-]*\\b([^>]*)>");

    /**
     * Start offset of every <par> of a SMIL file -> its epub:type when skippable (else null):
     * DAISY 3 customTest on the par or an enclosing seq, DAISY 2.02 system-required
     * on the par, its text or an enclosing seq.
     */
    private static Map<Integer, String> skippableParTypes(String text) {
        Map<String, String> bookStructs = new HashMap<String, String>(); // customTest id -> bookStruct
        Matcher cm = CUSTOM_TEST.matcher(text);
        while (cm.find()) {
            Map<String, String> a = attributes(cm.group(1));
            if (a.get("id") != null) {
                bookStructs.put(a.get("id"), nonNull(a.get("bookStruct")));
            }
        }
        Map<Integer, String> types = new HashMap<Integer, String>();
        List<String> seqs = new ArrayList<String>(); // type of every open seq (null: not skippable)
        int currentPar = -1;
        Matcher m = SMIL_TAG.matcher(text);
        while (m.find()) {
            String name = m.group(2).toLowerCase(Locale.ROOT);
            boolean selfClosing = !m.group(4).isEmpty();
            if (!m.group(1).isEmpty()) {
                if ("seq".equals(name) && !seqs.isEmpty()) {
                    seqs.remove(seqs.size() - 1);
                } else if ("par".equals(name)) {
                    currentPar = -1;
                }
                continue;
            }
            String own = smilSkippableType(attributes(m.group(3)), bookStructs);
            String inherited = seqs.isEmpty() ? null : seqs.get(seqs.size() - 1);
            if ("seq".equals(name)) {
                if (!selfClosing) {
                    seqs.add((own != null) ? own : inherited);
                }
            } else if ("par".equals(name)) {
                types.put(m.start(), (own != null) ? own : inherited);
                currentPar = selfClosing ? -1 : m.start();
            } else if ((currentPar >= 0) && (own != null) && (types.get(currentPar) == null)) {
                types.put(currentPar, own); // <text system-required="...">
            }
        }
        return types;
    }

    private static String smilSkippableType(Map<String, String> a, Map<String, String> bookStructs) {
        String customTest = a.get("customTest");
        if (customTest != null) {
            for (String id : customTest.trim().split("\\s+")) {
                String t = customTestType(id, bookStructs.get(id));
                if (t != null) {
                    return t;
                }
            }
        }
        String required = a.get("system-required");
        if (required != null) {
            switch (required.trim().toLowerCase(Locale.ROOT)) {
                case "pagenumber-on": return "pagebreak";
                case "footnote-on":   return "note";
                case "sidebar-on":    return "sidebar";
                case "prodnote-on":   return "z3998:production";
                default:              return null;
            }
        }
        return null;
    }

    // DAISY 3 customTest: by bookStruct, else by the usual ids
    private static String customTestType(String id, String bookStruct) {
        if ((bookStruct != null) && !bookStruct.isEmpty()) {
            switch (bookStruct.toUpperCase(Locale.ROOT)) {
                case "PAGE_NUMBER":            return "pagebreak";
                case "NOTE":                   return "note";
                case "NOTE_REFERENCE":         return "noteref";
                case "ANNOTATION":             return "annotation";
                case "SIDEBAR":                return "sidebar";
                case "OPTIONAL_PRODUCER_NOTE": return "z3998:production";
                default:                       return null; // e.g. LINE_NUMBER
            }
        }
        switch (id.toLowerCase(Locale.ROOT)) {
            case "normal": case "front": case "special": case "page": case "pagenum": case "pagenumber":
                return "pagebreak";
            case "note": case "footnote": case "endnote": case "rearnote":
                return "note";
            case "noteref": case "annoref":
                return "noteref";
            case "annotation":
                return "annotation";
            case "sidebar":
                return "sidebar";
            case "prodnote": case "optional-prodnote":
                return "z3998:production";
            default:
                return null;
        }
    }

    // DAISY 2.02 content and NCC: the class of the element
    private static String daisy2ClassType(String classes) {
        if (classes == null) {
            return null;
        }
        for (String c : classes.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            switch (c) {
                case "page-normal": case "page-front": case "page-special":
                    return "pagebreak";
                case "noteref":
                    return "noteref";
                case "footnote": case "note":
                    return "note";
                case "sidebar":
                    return "sidebar";
                case "prodnote": case "optional-prodnote":
                    return "z3998:production";
                default:
                    break;
            }
        }
        return null;
    }

    // DAISY 2.02 full text: the pars whose target element has a page number, note... class
    private static void markDaisy2Classes(String html, List<Par> list) {
        if (list == null) {
            return;
        }
        Map<String, String> classOfId = new HashMap<String, String>();
        Matcher m = START_TAG.matcher(html);
        while (m.find()) {
            Map<String, String> a = attributes(m.group(1));
            if ((a.get("id") != null) && (a.get("class") != null)) {
                classOfId.put(a.get("id"), a.get("class"));
            }
        }
        for (Par p : list) {
            if ((p.type == null) && (p.frag != null)) {
                p.type = daisy2ClassType(classOfId.get(p.frag));
            }
        }
    }

    // ---- DTBook -> XHTML ------------------------------------------------------------

    private static final Map<String, String> DTBOOK_EPUB_TYPES = new HashMap<String, String>();
    static {
        String[][] map = {
            { "pagenum", "pagebreak" }, { "noteref", "noteref" }, { "annoref", "noteref" }, { "note", "note" },
            { "annotation", "annotation" }, { "sidebar", "sidebar" }, { "prodnote", "z3998:production" },
        };
        for (String[] e : map) {
            DTBOOK_EPUB_TYPES.put(e[0], e[1]);
        }
    }

    private static final Map<String, String> DTBOOK_TAGS = new HashMap<String, String>();
    static {
        String[][] map = {
            { "frontmatter", "section" }, { "bodymatter", "section" }, { "rearmatter", "section" },
            { "level", "section" }, { "level1", "section" }, { "level2", "section" }, { "level3", "section" },
            { "level4", "section" }, { "level5", "section" }, { "level6", "section" },
            { "h1", "h1" }, { "h2", "h2" }, { "h3", "h3" }, { "h4", "h4" }, { "h5", "h5" }, { "h6", "h6" },
            { "doctitle", "h1" }, { "docauthor", "p" }, { "covertitle", "p" },
            { "p", "p" }, { "br", "br" }, { "hr", "hr" },
            { "list", "ul" }, { "li", "li" }, { "lic", "span" }, { "dl", "dl" }, { "dt", "dt" }, { "dd", "dd" },
            { "table", "table" }, { "thead", "thead" }, { "tbody", "tbody" }, { "tfoot", "tfoot" }, { "tr", "tr" },
            { "td", "td" }, { "th", "th" }, { "caption", "caption" }, { "col", "col" }, { "colgroup", "colgroup" },
            { "img", "img" }, { "imggroup", "figure" }, { "blockquote", "blockquote" },
            { "em", "em" }, { "strong", "strong" }, { "sub", "sub" }, { "sup", "sup" }, { "code", "code" }, { "kbd", "kbd" },
            { "q", "q" }, { "cite", "cite" }, { "abbr", "abbr" }, { "acronym", "abbr" }, { "dfn", "dfn" }, { "samp", "samp" },
            { "a", "a" }, { "div", "div" }, { "span", "span" }, { "sent", "span" }, { "w", "span" },
            { "pagenum", "span" }, { "noteref", "span" }, { "annoref", "span" }, { "linenum", "span" },
            { "prodnote", "div" }, { "sidebar", "div" }, { "note", "div" }, { "annotation", "div" }, { "epigraph", "div" },
            { "byline", "p" }, { "dateline", "p" }, { "bridgehead", "p" }, { "linegroup", "div" }, { "line", "div" },
            { "poem", "div" }, { "address", "div" }, { "author", "p" }, { "title", "p" }, { "bdo", "span" },
        };
        for (String[] e : map) {
            DTBOOK_TAGS.put(e[0], e[1]);
        }
    }

    private String dtbookToXhtml(String text, String[] titleOut) throws Exception {
        XMLStreamReader parser = newReader(text);
        StringBuilder out = new StringBuilder();
        List<String> open = new ArrayList<String>(); // output tag (or null: skipped) per open input element
        int skipDepth = 0;
        int level = 0;
        boolean inHeading = false;
        StringBuilder headingText = new StringBuilder();
        while (parser.hasNext()) {
            int event = parser.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = parser.getLocalName();
                if (skipDepth > 0) {
                    skipDepth++;
                    continue;
                }
                if ("head".equals(name)) {
                    skipDepth = 1;
                    continue;
                }
                if ("dtbook".equals(name) || "book".equals(name)) {
                    open.add(null);
                    continue;
                }
                if (name.startsWith("level")) {
                    level++;
                }
                String tag = DTBOOK_TAGS.get(name);
                if ("hd".equals(name)) {
                    tag = "h" + Math.max(1, Math.min(6, level));
                }
                if (tag == null) {
                    tag = "span";
                }
                StringBuilder attrs = new StringBuilder();
                String id = parser.getAttributeValue(null, "id");
                if (id != null) {
                    attrs.append(" id=\"").append(escapeAttr(id)).append('"');
                }
                if (!tag.equals(name)) {
                    attrs.append(" class=\"dtb-").append(escapeAttr(name)).append('"');
                }
                String epubType = DTBOOK_EPUB_TYPES.get(name);
                if (epubType != null) {
                    attrs.append(" epub:type=\"").append(epubType).append('"');
                }
                String lang = parser.getAttributeValue("http://www.w3.org/XML/1998/namespace", "lang");
                if (lang != null) {
                    attrs.append(" lang=\"").append(escapeAttr(lang)).append('"');
                }
                if ("img".equals(tag)) {
                    String src = parser.getAttributeValue(null, "src");
                    String alt = parser.getAttributeValue(null, "alt");
                    attrs.append(" src=\"").append(escapeAttr(nonNull(src))).append('"');
                    attrs.append(" alt=\"").append(escapeAttr(nonNull(alt))).append('"');
                }
                if ("a".equals(tag)) {
                    String href = parser.getAttributeValue(null, "href");
                    if ((href != null) && !href.toLowerCase(Locale.ROOT).contains(".smil")) {
                        attrs.append(" href=\"").append(escapeAttr(href)).append('"');
                    }
                }
                for (String span : new String[]{ "colspan", "rowspan" }) {
                    String v = parser.getAttributeValue(null, span);
                    if (v != null) {
                        attrs.append(' ').append(span).append("=\"").append(escapeAttr(v)).append('"');
                    }
                }
                if ("ul".equals(tag) && "ol".equals(parser.getAttributeValue(null, "type"))) {
                    tag = "ol";
                }
                boolean empty = "br".equals(tag) || "hr".equals(tag) || "img".equals(tag) || "col".equals(tag);
                out.append('<').append(tag).append(attrs).append(empty ? "/>" : ">");
                open.add(empty ? "" : tag);
                if ((titleOut[0] == null) && tag.matches("h[1-6]")) {
                    inHeading = true;
                    headingText.setLength(0);
                }
            } else if ((event == XMLStreamConstants.CHARACTERS) || (event == XMLStreamConstants.CDATA) || (event == XMLStreamConstants.SPACE)) {
                if (skipDepth > 0) {
                    continue;
                }
                String t = parser.getText();
                out.append(escapeText(t));
                if (inHeading) {
                    headingText.append(t);
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (skipDepth > 0) {
                    skipDepth--;
                    continue;
                }
                if (open.isEmpty()) {
                    continue;
                }
                String tag = open.remove(open.size() - 1);
                if (parser.getLocalName().startsWith("level")) {
                    level--;
                }
                if ((tag != null) && !tag.isEmpty()) {
                    out.append("</").append(tag).append('>');
                    if (inHeading && tag.matches("h[1-6]")) {
                        inHeading = false;
                        String h = headingText.toString().replaceAll("\\s+", " ").trim();
                        if (!h.isEmpty()) {
                            titleOut[0] = h;
                        }
                    }
                }
            }
        }
        return xhtml(nonNull(titleOut[0]), out.toString());
    }

    // StAX reader that does not load DTDs; the named entities they declare are replaced first
    private static XMLStreamReader newReader(String text) throws Exception {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        return factory.createXMLStreamReader(new StringReader(prepareXml(text)));
    }

    private static final Map<String, String> NAMED_ENTITIES = new HashMap<String, String>();
    static {
        String[][] e = {
            { "nbsp", "\u00a0" }, { "ensp", "\u2002" }, { "emsp", "\u2003" }, { "thinsp", "\u2009" },
            { "mdash", "\u2014" }, { "ndash", "\u2013" }, { "hellip", "\u2026" }, { "middot", "\u00b7" },
            { "lsquo", "\u2018" }, { "rsquo", "\u2019" }, { "ldquo", "\u201c" }, { "rdquo", "\u201d" },
            { "laquo", "\u00ab" }, { "raquo", "\u00bb" }, { "copy", "\u00a9" }, { "reg", "\u00ae" },
            { "times", "\u00d7" }, { "divide", "\u00f7" }, { "deg", "\u00b0" }, { "bull", "\u2022" },
        };
        for (String[] x : e) {
            NAMED_ENTITIES.put(x[0], x[1]);
        }
    }

    // drop the XML declaration (the text is decoded already) and the DOCTYPE,
    // and replace the named entities other than the XML ones
    private static String prepareXml(String text) {
        String s = text.startsWith("\uFEFF") ? text.substring(1) : text;
        s = s.replaceFirst("^\\s*<\\?xml[^>]*\\?>", "");
        s = s.replaceFirst("(?s)<!DOCTYPE[^>\\[]*(\\[.*?\\])?\\s*>", "");
        Matcher m = Pattern.compile("&([A-Za-z][A-Za-z0-9]*);").matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String name = m.group(1);
            String rep;
            if (name.equals("amp") || name.equals("lt") || name.equals("gt") || name.equals("quot") || name.equals("apos")) {
                rep = "&" + name + ";";
            } else {
                String c = NAMED_ENTITIES.get(name);
                rep = (c != null) ? ("&#" + c.codePointAt(0) + ";") : "";
            }
            m.appendReplacement(out, Matcher.quoteReplacement(rep));
        }
        m.appendTail(out);
        return out.toString();
    }

    // ---- OPF / nav / SMIL 3.0 output -----------------------------------------------

    private void writePackage(File dstRoot, LinkedHashMap<String, List<Par>> docs, Map<String, String> docTitles, List<NavItem> nav) throws Exception {
        StringBuilder manifest = new StringBuilder();
        StringBuilder spine = new StringBuilder();
        StringBuilder durations = new StringBuilder();
        LinkedHashSet<String> audios = new LinkedHashSet<String>();
        double total = 0;
        int n = 0;
        for (Map.Entry<String, List<Par>> e : docs.entrySet()) {
            n++;
            String doc = e.getKey();
            String docId = "doc" + n;
            String smilId = null;
            List<Par> list = e.getValue();
            boolean hasAudio = false;
            for (Par p : list) {
                if (!p.clips.isEmpty()) {
                    hasAudio = true;
                    break;
                }
            }
            if (hasAudio) {
                smilId = "smil" + n;
                String smilPath = this.base + SMIL_PREFIX + String.format(Locale.ROOT, "%04d", n) + ".smil";
                double d = writeSmil(dstRoot, smilPath, doc, list, audios);
                total += d;
                manifest.append("<item id=\"").append(smilId).append("\" href=\"").append(escapeAttr(relative(this.base, smilPath)))
                        .append("\" media-type=\"application/smil+xml\"/>\n");
                durations.append("<meta property=\"media:duration\" refines=\"#").append(smilId).append("\">")
                         .append(clockString(d)).append("</meta>\n");
            }
            manifest.append("<item id=\"").append(docId).append("\" href=\"").append(escapeAttr(relative(this.base, doc)))
                    .append("\" media-type=\"application/xhtml+xml\"")
                    .append((smilId != null) ? (" media-overlay=\"" + smilId + "\"") : "").append("/>\n");
            spine.append("<itemref idref=\"").append(docId).append("\"/>\n");
        }
        int a = 0;
        for (String audio : audios) {
            a++;
            manifest.append("<item id=\"audio").append(a).append("\" href=\"").append(escapeAttr(relative(this.base, audio)))
                    .append("\" media-type=\"").append(audioType(audio)).append("\"/>\n");
        }
        manifest.append("<item id=\"nav\" href=\"").append(NAV_NAME).append("\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n");
        writeFile(dstRoot, this.base + NAV_NAME, navDocument(nav, docs, docTitles));

        String lang = this.language.isEmpty() ? "und" : this.language;
        String id = this.identifier.isEmpty() ? ("daisy-" + Integer.toHexString(this.title.hashCode())) : this.identifier;
        String opf = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"uid\" xml:lang=\"" + escapeAttr(lang) + "\">\n"
                + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n"
                + "<dc:identifier id=\"uid\">" + escapeText(id) + "</dc:identifier>\n"
                + "<dc:title>" + escapeText(this.title) + "</dc:title>\n"
                + (this.creator.isEmpty() ? "" : ("<dc:creator>" + escapeText(this.creator) + "</dc:creator>\n"))
                + "<dc:language>" + escapeText(lang) + "</dc:language>\n"
                + "<meta property=\"dcterms:modified\">2000-01-01T00:00:00Z</meta>\n"
                + (this.narrator.isEmpty() ? "" : ("<meta property=\"media:narrator\">" + escapeText(this.narrator) + "</meta>\n"))
                + ((total > 0) ? ("<meta property=\"media:duration\">" + clockString(total) + "</meta>\n") : "")
                + durations
                + "</metadata>\n"
                + "<manifest>\n" + manifest + "</manifest>\n"
                + "<spine>\n" + spine + "</spine>\n"
                + "</package>\n";
        writeFile(dstRoot, this.base + OPF_NAME, opf);
    }

    // returns the duration of the clips with a known end
    private double writeSmil(File dstRoot, String smilPath, String doc, List<Par> list, LinkedHashSet<String> audios) throws Exception {
        String dir = dirOf(smilPath);
        String docHref = relative(dir, doc);
        StringBuilder s = new StringBuilder();
        s.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
         .append("<smil xmlns=\"http://www.w3.org/ns/SMIL\" xmlns:epub=\"http://www.idpf.org/2007/ops\" version=\"3.0\">\n<body>\n")
         .append("<seq id=\"seq1\" epub:textref=\"").append(escapeAttr(docHref)).append("\">\n");
        // flatten: one clip per par; a par whose clips are in different files keeps the first one,
        // so that every text fragment appears once
        List<Par> flat = new ArrayList<Par>();
        LinkedHashSet<String> seen = new LinkedHashSet<String>();
        for (Par p : list) {
            if (p.clips.isEmpty() || (p.frag == null) || seen.contains(p.frag)) {
                continue;
            }
            seen.add(p.frag);
            flat.add(p);
        }
        double total = 0;
        for (int i = 0; i < flat.size(); i++) {
            Par p = flat.get(i);
            Clip c = p.clips.get(0);
            double end = c.end;
            // make consecutive fragments of the same file contiguous
            if (i + 1 < flat.size()) {
                Clip next = flat.get(i + 1).clips.get(0);
                if (next.audio.equals(c.audio) && (next.begin >= c.begin) && ((end < 0) || (Math.abs(next.begin - end) < 2.0))) {
                    end = next.begin;
                }
            }
            audios.add(c.audio);
            s.append("<par id=\"p").append(i + 1).append('"').append((p.type != null) ? (" epub:type=\"" + p.type + "\"") : "").append("><text src=\"").append(escapeAttr(docHref)).append('#').append(escapeAttr(p.frag))
             .append("\"/><audio src=\"").append(escapeAttr(relative(dir, c.audio))).append("\" clipBegin=\"").append(seconds(c.begin)).append('"');
            if (end >= 0) {
                s.append(" clipEnd=\"").append(seconds(end)).append('"');
                total += Math.max(0, end - c.begin);
            }
            s.append("/></par>\n");
        }
        s.append("</seq>\n</body>\n</smil>\n");
        writeFile(dstRoot, smilPath, s.toString());
        return total;
    }

    private String navDocument(List<NavItem> nav, LinkedHashMap<String, List<Par>> docs, Map<String, String> docTitles) {
        StringBuilder s = new StringBuilder();
        s.append("<nav epub:type=\"toc\" id=\"toc\"><h1>").append(escapeText(this.title)).append("</h1>\n");
        List<NavItem> items = new ArrayList<NavItem>();
        for (NavItem item : nav) {
            if ((item.target != null) && (item.label != null) && !item.label.isEmpty()) {
                items.add(item);
            }
        }
        if (items.isEmpty()) {
            // no usable navigation: one entry per document
            for (String doc : docs.keySet()) {
                NavItem item = new NavItem();
                item.level  = 1;
                item.label  = nonNull(docTitles.get(doc));
                item.target = doc;
                items.add(item);
            }
        }
        int depth = 0;
        for (int i = 0; i < items.size(); i++) {
            NavItem item = items.get(i);
            int level = Math.max(1, Math.min(item.level, depth + 1));
            if (level > depth) {
                while (depth < level) {
                    s.append("<ol>");
                    depth++;
                }
            } else {
                s.append("</li>");
                while (depth > level) {
                    s.append("</ol></li>");
                    depth--;
                }
            }
            s.append("\n<li><a href=\"").append(escapeAttr(relative(this.base, item.target))).append("\">")
             .append(escapeText(item.label)).append("</a>");
        }
        while (depth > 0) {
            s.append("</li></ol>");
            depth--;
        }
        s.append("\n</nav>\n");
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
             + "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n"
             + "<head><meta charset=\"UTF-8\"/><title>" + escapeText(this.title) + "</title></head>\n"
             + "<body>\n" + s + "</body>\n</html>\n";
    }

    private String xhtml(String title, String body) {
        String lang = this.language.isEmpty() ? "" : (" xml:lang=\"" + escapeAttr(this.language) + "\" lang=\"" + escapeAttr(this.language) + "\"");
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
             + "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"" + lang + ">\n"
             + "<head><meta charset=\"UTF-8\"/><title>" + escapeText(title) + "</title></head>\n"
             + "<body>\n" + body + "\n</body>\n</html>\n";
    }

    // declare UTF-8 in a re-encoded (X)HTML document
    private static String toUtf8Markup(String text) {
        String s = text;
        if (s.startsWith("\uFEFF")) {
            s = s.substring(1);
        }
        s = s.replaceFirst("(<\\?xml[^>]*encoding\\s*=\\s*)([\"'])[^\"']*([\"'])", "$1$2UTF-8$3");
        s = s.replaceAll("(?i)(<meta[^>]*charset\\s*=\\s*[\"']?)[A-Za-z0-9_\\-]+", "$1UTF-8");
        return s;
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private String readText(String path) throws Exception {
        String s = readTextOrNull(path);
        if (s == null) {
            throw new java.io.FileNotFoundException(path);
        }
        return s;
    }

    private String readTextOrNull(String path) {
        try {
            ZipEntry e = this.zip.getEntry(path);
            if (e == null) {
                String real = this.lowerNames.get(path.toLowerCase(Locale.ROOT));
                e = (real != null) ? this.zip.getEntry(real) : null;
            }
            return (e == null) ? null : decode(readBytes(this.zip, e));
        } catch (Exception ex) {
            System.err.println(TAG + ": " + "cannot read " + path + ": " + ex);
            return null;
        }
    }

    private boolean sameFile(String a, String b) {
        return (a != null) && (b != null) && a.equalsIgnoreCase(b);
    }

    private static byte[] readBytes(ZipFile zip, ZipEntry e) throws Exception {
        InputStream is = zip.getInputStream(e);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            is.close();
        }
    }

    private static void writeFile(File root, String path, String content) throws Exception {
        File f = new File(root, path);
        String canonicalRoot = root.getCanonicalPath();
        if (!f.getCanonicalPath().startsWith(canonicalRoot)) {
            throw new SecurityException("path outside the destination: " + path);
        }
        File parent = f.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        OutputStream os = new FileOutputStream(f);
        try {
            os.write(content.getBytes(StandardCharsets.UTF_8));
        } finally {
            os.close();
        }
    }

    // ---- text decoding ----------------------------------------------------------

    /** CP932 (windows-31j), the Windows variant of Shift_JIS used by Japanese DAISY tools. */
    public static Charset cp932() {
        return Charset.forName("windows-31j");
    }

    public static boolean isValidUtf8(byte[] b) {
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

    private static final Pattern XML_ENCODING  = Pattern.compile("<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_CHARSET  = Pattern.compile("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_CHARSET   = Pattern.compile("@charset\\s+[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

    /** Decode a text file: declared encoding, else UTF-8 when valid, else CP932. */
    public static String decode(byte[] b) {
        if ((b.length >= 3) && ((b[0] & 0xff) == 0xEF) && ((b[1] & 0xff) == 0xBB) && ((b[2] & 0xff) == 0xBF)) {
            return new String(b, 3, b.length - 3, StandardCharsets.UTF_8);
        }
        String head = new String(b, 0, Math.min(b.length, 2048), StandardCharsets.ISO_8859_1);
        String declared = null;
        Matcher m = XML_ENCODING.matcher(head);
        if (m.find()) {
            declared = m.group(1);
        } else if ((m = CSS_CHARSET.matcher(head)).find()) {
            declared = m.group(1);
        } else {
            m = META_CHARSET.matcher(head);
            if (m.find()) {
                declared = m.group(1);
            }
        }
        Charset cs = charsetFor(declared);
        boolean utf8 = isValidUtf8(b);
        if ((cs == null) || (StandardCharsets.UTF_8.equals(cs) && !utf8)) {
            cs = utf8 ? StandardCharsets.UTF_8 : cp932();
        }
        return new String(b, (cs != null) ? cs : StandardCharsets.UTF_8);
    }

    private static Charset charsetFor(String name) {
        if (name == null) {
            return null;
        }
        String n = name.trim().toLowerCase(Locale.ROOT);
        if (n.equals("shift_jis") || n.equals("shift-jis") || n.equals("sjis") || n.equals("x-sjis")
                || n.equals("ms932") || n.equals("cp932") || n.equals("windows-31j") || n.equals("ms_kanji")) {
            return cp932();
        }
        if (n.equals("utf-8") || n.equals("utf8")) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.isSupported(name.trim()) ? Charset.forName(name.trim()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- markup ---------------------------------------------------------------------

    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Za-z_:][\\w:.\\-]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>\"']+))");

    private static Map<String, String> attributes(String s) {
        Map<String, String> a = new HashMap<String, String>();
        if (s == null) {
            return a;
        }
        Matcher m = ATTRIBUTE.matcher(s);
        while (m.find()) {
            String v = (m.group(3) != null) ? m.group(3) : ((m.group(4) != null) ? m.group(4) : m.group(5));
            a.put(m.group(1), unescape(v));
        }
        return a;
    }

    private static String firstElementText(String xml, String localName) {
        Matcher m = Pattern.compile("<(?:[\\w]+:)?" + localName + "\\b[^>]*>(.*?)</(?:[\\w]+:)?" + localName + "\\s*>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(xml);
        return m.find() ? unescape(stripTags(m.group(1))).trim() : "";
    }

    private static String stripTags(String s) {
        return s.replaceAll("(?s)<!--.*?-->", "").replaceAll("<[^>]*>", "");
    }

    private static String unescape(String s) {
        if ((s == null) || (s.indexOf('&') < 0)) {
            return s;
        }
        StringBuilder out = new StringBuilder();
        Matcher m = Pattern.compile("&(#x[0-9A-Fa-f]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);").matcher(s);
        int last = 0;
        while (m.find()) {
            out.append(s, last, m.start());
            String e = m.group(1);
            if (e.startsWith("#x")) {
                out.appendCodePoint(Integer.parseInt(e.substring(2), 16));
            } else if (e.startsWith("#")) {
                out.appendCodePoint(Integer.parseInt(e.substring(1)));
            } else if (e.equals("amp")) {
                out.append('&');
            } else if (e.equals("lt")) {
                out.append('<');
            } else if (e.equals("gt")) {
                out.append('>');
            } else if (e.equals("quot")) {
                out.append('"');
            } else if (e.equals("apos")) {
                out.append('\'');
            } else {
                out.append('\u00a0');
            }
            last = m.end();
        }
        out.append(s.substring(last));
        return out.toString();
    }

    private static String escapeText(String s) {
        return nonNull(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String escapeAttr(String s) {
        return escapeText(s).replace("\"", "&quot;");
    }

    // ---- paths -----------------------------------------------------------------------

    private static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return (i < 0) ? "" : path.substring(0, i + 1);
    }

    private static String stripFragment(String href) {
        int i = href.indexOf('#');
        return (i < 0) ? href : href.substring(0, i);
    }

    private static String fragmentOf(String href) {
        int i = href.indexOf('#');
        return ((i < 0) || (i == href.length() - 1)) ? null : href.substring(i + 1);
    }

    // zip path of href relative to dir (keeps the fragment)
    private static String resolve(String dir, String href) {
        String h = href.trim().replace('\\', '/');
        String frag = "";
        int hash = h.indexOf('#');
        if (hash >= 0) {
            frag = h.substring(hash);
            h = h.substring(0, hash);
        }
        if (h.isEmpty()) {
            return dir + frag;
        }
        if (h.indexOf('%') >= 0) {
            try {
                h = java.net.URLDecoder.decode(h.replace("+", "%2B"), "UTF-8");
            } catch (Exception e) {
                // nop
            }
        }
        String joined = h.startsWith("/") ? h.substring(1) : (dir + h);
        List<String> parts = new ArrayList<String>();
        for (String p : joined.split("/")) {
            if (p.isEmpty() || p.equals(".")) {
                continue;
            }
            if (p.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
                continue;
            }
            parts.add(p);
        }
        return String.join("/", parts) + frag;
    }

    // href of target (zip path, may have a fragment) from the directory fromDir
    private static String relative(String fromDir, String target) {
        if (target.startsWith(fromDir)) {
            return target.substring(fromDir.length());
        }
        String[] from = fromDir.isEmpty() ? new String[0] : fromDir.substring(0, fromDir.length() - 1).split("/");
        String[] to = target.split("/");
        int common = 0;
        while ((common < from.length) && (common < to.length - 1) && from[common].equals(to[common])) {
            common++;
        }
        StringBuilder s = new StringBuilder();
        for (int i = common; i < from.length; i++) {
            s.append("../");
        }
        for (int i = common; i < to.length; i++) {
            s.append(to[i]);
            if (i < to.length - 1) {
                s.append('/');
            }
        }
        return s.toString();
    }

    // ---- time ---------------------------------------------------------------------------

    /** Seconds of a SMIL / DAISY clock value ("npt=1.2s", "0:00:01.234", "1234ms", "2min"), or -1. */
    static double parseClock(String value) {
        if (value == null) {
            return -1;
        }
        String v = value.trim();
        if (v.startsWith("npt=")) {
            v = v.substring(4);
        }
        try {
            if (v.endsWith("ms")) {
                return Double.parseDouble(v.substring(0, v.length() - 2)) / 1000.0;
            }
            if (v.endsWith("min")) {
                return Double.parseDouble(v.substring(0, v.length() - 3)) * 60.0;
            }
            if (v.endsWith("h")) {
                return Double.parseDouble(v.substring(0, v.length() - 1)) * 3600.0;
            }
            if (v.endsWith("s")) {
                return Double.parseDouble(v.substring(0, v.length() - 1));
            }
            if (v.contains(":")) {
                String[] p = v.split(":");
                double s = 0;
                for (String part : p) {
                    s = s * 60 + Double.parseDouble(part);
                }
                return s;
            }
            return v.isEmpty() ? -1 : Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String seconds(double s) {
        return String.format(Locale.ROOT, "%.3fs", Math.max(0, s));
    }

    // H:MM:SS.mmm, or "" if unknown
    static String clockString(double s) {
        if (s <= 0) {
            return "";
        }
        long ms = Math.round(s * 1000);
        long h = ms / 3600000;
        long m = (ms / 60000) % 60;
        double sec = (ms % 60000) / 1000.0;
        return String.format(Locale.ROOT, "%d:%02d:%06.3f", h, m, sec);
    }

    private static String audioType(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".mp3") || p.endsWith(".mp2") || p.endsWith(".mpg")) {
            return "audio/mpeg";
        }
        if (p.endsWith(".mp4") || p.endsWith(".m4a") || p.endsWith(".aac")) {
            return "audio/mp4";
        }
        if (p.endsWith(".wav")) {
            return "audio/wav";
        }
        if (p.endsWith(".ogg") || p.endsWith(".oga")) {
            return "audio/ogg";
        }
        return "application/octet-stream";
    }

    static boolean isAudio(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String ext : AUDIO_EXTENSIONS) {
            if (n.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static String nonNull(String s) {
        return (s == null) ? "" : s;
    }

    private static String firstNonNull(String a, String b) {
        return (a != null) ? a : b;
    }
}
