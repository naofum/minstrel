//
// Producer mode (proofreading) storage and export.
//
// Marks taken while listening to a book are stored with the library item data
// (key "proofread", "marks": array of records) so that they are removed
// together with the book and never overwritten by the library scanner.
//
// This file has no UI: the reader toolbar lives in rb.epub.reader.js and the
// settings page handlers in rb.settings.js. It is loaded by the EPUB reader
// page and by the settings page.
//

// be strict, be safe
'use strict';

/** @namespace RB */
var RB = RB || {};

/** @namespace RB.Producer */
RB.Producer = RB.Producer || {};

RB.Producer.markCounter = 0;

// is the producer mode enabled? (Settings > Proofreading)
RB.Producer.isEnabled = function() {
    return (RB.Storage.isAppParameterTrue(RB.Storage.Keys.PRODUCER_MODE) === true);
};

// export format: 'csv' or 'json'
RB.Producer.getFormat = function() {
    var f = RB.Storage.get(RB.Storage.Keys.PRODUCER_LOG_FORMAT);
    if ((f !== 'csv') && (f !== 'json')) {
        f = 'csv';
    }
    return f;
};

// ---- marks of one book --------------------------------------------------

// all the marks of a book, in the order they were taken (array, possibly empty)
RB.Producer.getMarks = function(itemID) {
    if (!itemID) {
        return [];
    }
    var marks = RB.App.readItemData(itemID, ['proofread', 'marks']);
    if (!marks || (!(Array.isArray ? Array.isArray(marks) : (marks instanceof Array)))) {
        return [];
    }
    return marks;
};

RB.Producer.setMarks = function(itemID, marks) {
    if (!itemID) {
        return false;
    }
    RB.App.saveItemData(itemID, ['proofread', 'marks'], marks || []);
    return true;
};

// marks sorted in reading order: chapter index, position in the chapter, time
RB.Producer.getSortedMarks = function(itemID) {
    var marks = RB.Producer.getMarks(itemID).slice();
    marks.sort(function(a, b) {
        var ai = (a.chapter && (typeof a.chapter.index === 'number')) ? a.chapter.index : 999999;
        var bi = (b.chapter && (typeof b.chapter.index === 'number')) ? b.chapter.index : 999999;
        if (ai !== bi) {
            return ai - bi;
        }
        var as = (typeof a.seq === 'number') ? a.seq : 999999;
        var bs = (typeof b.seq === 'number') ? b.seq : 999999;
        if (as !== bs) {
            return as - bs;
        }
        return ((a.epochMs || 0) - (b.epochMs || 0));
    });
    return marks;
};

RB.Producer.countMarks = function(itemID) {
    return RB.Producer.getMarks(itemID).length;
};

// build a complete mark record from the fields of the current playback
// location (see EPUBRenderer.getPlaybackLocation) and a few context fields
RB.Producer.buildMark = function(fields) {
    if ((!fields) || (!fields.chapter)) {
        return null;
    }
    var now = new Date();
    RB.Producer.markCounter++;
    return {
        'id':         'm-' + now.getTime() + '-' + RB.Producer.markCounter,
        'at':         RB.Producer.isoLocal(now),
        'epochMs':    now.getTime(),
        'mode':       (fields.mode === 'mo') ? 'mo' : 'tts',
        'chapter': {
            'index':  (typeof fields.chapter.index === 'number') ? fields.chapter.index : null,
            'href':   fields.chapter.href || '',
            'label':  fields.chapter.label || ''
        },
        'elementId':  fields.elementId || '',
        'seq':        (typeof fields.seq === 'number') ? fields.seq : null,
        'text':       fields.text || '',
        'sourceText': fields.sourceText || null,
        'prevText':   fields.prevText || null,
        'nextText':   fields.nextText || null,
        'audio':      fields.audio || null,
        'rate':       (typeof fields.rate === 'number') ? fields.rate : 1.0
    };
};

// returns the new number of marks, or -1 on error
RB.Producer.addMark = function(itemID, mark) {
    if ((!itemID) || (!mark)) {
        return -1;
    }
    var marks = RB.Producer.getMarks(itemID).slice();
    marks.push(mark);
    if (!RB.Producer.setMarks(itemID, marks)) {
        return -1;
    }
    return marks.length;
};

// returns the new number of marks
RB.Producer.deleteMark = function(itemID, id) {
    var marks = RB.Producer.getMarks(itemID).slice();
    var out   = [];
    for (var i = 0; i < marks.length; i++) {
        if (marks[i].id !== id) {
            out.push(marks[i]);
        }
    }
    RB.Producer.setMarks(itemID, out);
    return out.length;
};

// ---- all books ----------------------------------------------------------

// { marks: total number of marks, books: number of books with marks }
RB.Producer.countAll = function() {
    var books = RB.Storage.getDictionary(RB.Storage.Keys.LIBRARY_BOOKS) || {};
    var ids   = Object.keys(books);
    var marks = 0;
    var withMarks = 0;
    for (var i = 0; i < ids.length; i++) {
        var n = RB.Producer.countMarks(ids[i]);
        if (n > 0) {
            marks += n;
            withMarks++;
        }
    }
    return { 'marks': marks, 'books': withMarks };
};

// delete the marks of all the books in the library
RB.Producer.clearAll = function() {
    var books = RB.Storage.getDictionary(RB.Storage.Keys.LIBRARY_BOOKS) || {};
    var ids   = Object.keys(books);
    for (var i = 0; i < ids.length; i++) {
        RB.App.deleteItemData(ids[i], ['proofread']);
    }
};

// library metadata of a book: { id, title, author, format }
RB.Producer.getBookInfo = function(itemID) {
    var books = RB.Storage.getDictionary(RB.Storage.Keys.LIBRARY_BOOKS) || {};
    var b     = books[itemID];
    var info  = { 'id': itemID, 'title': '', 'author': '', 'format': '' };
    if (!b) {
        return info;
    }
    info.title  = b.title || '';
    info.format = b.mainFormat || '';
    var fmt = (b.formats) ? b.formats[b.mainFormat] : null;
    if ((fmt) && (fmt.metadata) && (fmt.metadata.author)) {
        info.author = fmt.metadata.author;
    }
    return info;
};

// books with marks, sorted by title:
// [ { id, title, author, format, marks: [ sorted marks ] } ]
RB.Producer.collectAll = function() {
    var books = RB.Storage.getDictionary(RB.Storage.Keys.LIBRARY_BOOKS) || {};
    var ids   = Object.keys(books);
    var out   = [];
    for (var i = 0; i < ids.length; i++) {
        var info  = RB.Producer.getBookInfo(ids[i]);
        var marks = RB.Producer.getSortedMarks(ids[i]);
        if (marks.length > 0) {
            info.marks = marks;
            out.push(info);
        }
    }
    out.sort(function(a, b) {
        var at = (a.title || '').toLowerCase();
        var bt = (b.title || '').toLowerCase();
        if (at < bt) {
            return -1;
        }
        if (at > bt) {
            return 1;
        }
        return 0;
    });
    return out;
};

// ---- export -------------------------------------------------------------

RB.Producer.CSV_COLUMNS = [
    'book_id', 'book_title', 'book_author', 'book_format',
    'chapter_index', 'chapter_label', 'chapter_href',
    'mode', 'seq', 'element_id', 'text', 'source_text', 'prev_text', 'next_text',
    'audio_src', 'clip_begin', 'clip_end', 'audio_elapsed', 'audio_time',
    'rate', 'marked_at'
];

RB.Producer.csvField = function(value) {
    if ((value === null) || (value === undefined)) {
        return '';
    }
    var s = String(value).replace(/\r\n|\r|\n/g, ' ');
    if ((s.indexOf(',') > -1) || (s.indexOf('"') > -1) || (s !== s.trim())) {
        return '"' + s.replace(/"/g, '""') + '"';
    }
    return s;
};

RB.Producer.toCSV = function(books) {
    var rows = [];
    rows.push(RB.Producer.CSV_COLUMNS.join(','));
    for (var b = 0; b < books.length; b++) {
        var book  = books[b];
        var marks = book.marks || [];
        for (var i = 0; i < marks.length; i++) {
            var m     = marks[i];
            var audio = m.audio || {};
            var row   = [
                book.id, book.title, book.author, book.format,
                (m.chapter) ? m.chapter.index : '', (m.chapter) ? m.chapter.label : '', (m.chapter) ? m.chapter.href : '',
                m.mode, m.seq, m.elementId, m.text, m.sourceText, m.prevText, m.nextText,
                audio.src, audio.clipBegin, audio.clipEnd, audio.elapsed, audio.time,
                m.rate, m.at
            ];
            var fields = [];
            for (var c = 0; c < row.length; c++) {
                fields.push(RB.Producer.csvField(row[c]));
            }
            rows.push(fields.join(','));
        }
    }
    // UTF-8 BOM so that spreadsheet applications detect the encoding
    return '\ufeff' + rows.join('\r\n') + '\r\n';
};

RB.Producer.toJSON = function(books) {
    var out = [];
    for (var b = 0; b < books.length; b++) {
        out.push({
            'id':     books[b].id,
            'title':  books[b].title,
            'author': books[b].author,
            'format': books[b].format,
            'marks':  books[b].marks || []
        });
    }
    return JSON.stringify({
        'version':    1,
        'exportedAt': RB.Producer.isoLocal(new Date()),
        'books':      out
    }, null, 2) + '\n';
};

// build the export file of all the books with marks:
// { filename, mime, text, marks, books } or null when there is nothing to export
RB.Producer.buildExport = function(format) {
    format = (format === 'json') ? 'json' : 'csv';
    var books = RB.Producer.collectAll();
    var marks = 0;
    for (var i = 0; i < books.length; i++) {
        marks += books[i].marks.length;
    }
    if (marks === 0) {
        return null;
    }
    var now = new Date();
    var p   = function(n) { return ((n < 10) ? '0' : '') + n; };
    var stamp = '' + now.getFullYear() + p(now.getMonth() + 1) + p(now.getDate()) + '-' + p(now.getHours()) + p(now.getMinutes()) + p(now.getSeconds());
    return {
        'filename': 'minstrel-proofread-' + stamp + '.' + format,
        'mime':     (format === 'json') ? 'application/json' : 'text/csv',
        'text':     (format === 'json') ? RB.Producer.toJSON(books) : RB.Producer.toCSV(books),
        'marks':    marks,
        'books':    books.length
    };
};

// ---- export (share) / save ----------------------------------------------

// browser download (PC / development backend)
RB.Producer.download = function(filename, mime, text) {
    try {
        var blob = new Blob([ text ], { 'type': mime + ';charset=utf-8' });
        var url  = window.URL.createObjectURL(blob);
        var a    = document.createElement('a');
        a.href = url;
        a.download = filename;
        a.style.display = 'none';
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        window.setTimeout(function() { window.URL.revokeObjectURL(url); }, 1000);
        return true;
    } catch (e) {
        return false;
    }
};

// export: Android share sheet (Commander "shareFile"), browser download on PC
RB.Producer.share = function() {
    var exp = RB.Producer.buildExport(RB.Producer.getFormat());
    if (!exp) {
        RB.UI.showNotification(RB.UI.i18n('txtProducerNoLogs'));
        return false;
    }
    if (RB.App.isAndroid()) {
        var params = JSON.stringify({ 'filename': exp.filename, 'mime': exp.mime, 'content': exp.text });
        Commander.createEvent('shareFile', params, function(result) {
            if (result === 'shared') {
                RB.UI.showNotification(RB.UI.i18n('txtProducerExportDone'));
            } else {
                RB.UI.showNotification(RB.UI.i18n('txtProducerShareFailed'));
            }
        }, function(err) {
            RB.UI.showNotification(RB.UI.i18n('txtProducerShareFailed'));
        });
    } else {
        if (RB.Producer.download(exp.filename, exp.mime, exp.text)) {
            RB.UI.showNotification(RB.UI.i18n('txtProducerExportDone'));
        } else {
            RB.UI.showNotification(RB.UI.i18n('txtProducerShareFailed'));
        }
    }
    return true;
};

// save: write the export file under <storage>/exports/ with Commander.writeToFile
RB.Producer.save = function() {
    var exp = RB.Producer.buildExport(RB.Producer.getFormat());
    if (!exp) {
        RB.UI.showNotification(RB.UI.i18n('txtProducerNoLogs'));
        return false;
    }
    var destination = 'exports/' + exp.filename;
    var params = JSON.stringify({ 'destination': destination, 'string': exp.text });
    Commander.createEvent('writeToFile', params, function(result) {
        if (result === 'filewritten') {
            RB.UI.showNotification(RB.UI.i18n('txtProducerSaveDone') + ': ' + destination);
        } else {
            RB.UI.showNotification(RB.UI.i18n('txtProducerSaveFailed'));
        }
    }, function(err) {
        RB.UI.showNotification(RB.UI.i18n('txtProducerSaveFailed'));
    });
    return true;
};

// ---- helpers -------------------------------------------------------------

RB.Producer.escapeHTML = function(s) {
    if ((s === null) || (s === undefined)) {
        return '';
    }
    return String(s)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
};

// ISO 8601 local date-time with the timezone offset, e.g. 2026-12-24T15:04:05+09:00
RB.Producer.isoLocal = function(d) {
    var p = function(n) { return ((n < 10) ? '0' : '') + n; };
    var off  = -d.getTimezoneOffset();
    var sign = (off >= 0) ? '+' : '-';
    var abs  = Math.abs(off);
    return '' + d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) +
        'T' + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds()) +
        sign + p(Math.floor(abs / 60)) + ':' + p(abs % 60);
};

// "mm:ss" or "hh:mm:ss" of a time in seconds
RB.Producer.formatClock = function(seconds) {
    if ((typeof seconds !== 'number') || isNaN(seconds) || (seconds < 0)) {
        return '';
    }
    return RB.Utilities.prettifyClockValue(seconds, true);
};

// "HH:MM" of an ISO date-time string
RB.Producer.formatTimeShort = function(iso) {
    var m = /T(\d\d:\d\d)/.exec(String(iso || ''));
    return (m) ? m[1] : '';
};
