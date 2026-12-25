//
// Old kana usage (historical kana) conversion for text-to-speech.
//
// Uses the kyukana library (https://github.com/naofum/kyukana) through the
// Commander bridge, so it works on both backends:
//   kyukanaDetect  {text}         -> "KYUKANA" | "GENDAI" | "UNKNOWN"
//   kyukanaConvert {texts: [...]} -> JSON array of the converted texts
//
// The conversion is applied only to the text sent to the TTS engine (the
// rendered book text, the highlighting and the producer log keep the original).
//

// be strict, be safe
'use strict';

/** @namespace RB */
var RB = RB || {};

/** @namespace RB.Kyukana */
RB.Kyukana = RB.Kyukana || {};

// characters of the book text sampled when opening a book to detect its kana style
RB.Kyukana.SAMPLE_LENGTH = 2000;
// shorter samples are not judged (the detector would answer UNKNOWN anyway)
RB.Kyukana.MIN_SAMPLE_LENGTH = 100;

// Settings > EPUB > Audio: convert old kana usage before text-to-speech (default on)
RB.Kyukana.isEnabled = function() {
    var v = RB.Storage.get(RB.Storage.Keys.TTS_KYUKANA_ENABLED);
    if (v === null) {
        return true;
    }
    return (RB.Storage.isJSONStringTrue(v) === true);
};

// ask the kana style of a text sample:
// callback('KYUKANA' | 'GENDAI' | 'UNKNOWN' | null)  (null on error)
RB.Kyukana.detect = function(text, callback) {
    if (!callback) {
        return;
    }
    if (!text) {
        callback(null);
        return;
    }
    try {
        Commander.createEvent('kyukanaDetect', JSON.stringify({ 'text': text }), function(result) {
            var s = ('' + result).replace(/\s+/g, '');
            if ((s !== 'KYUKANA') && (s !== 'GENDAI') && (s !== 'UNKNOWN')) {
                s = null;
            }
            callback(s);
        }, function(err) {
            callback(null);
        });
    } catch (e) {
        callback(null);
    }
};

// convert a list of texts (old kana usage -> modern kana):
// callback(array of strings, same length and order) or callback(null) on error
RB.Kyukana.convert = function(texts, callback) {
    if (!callback) {
        return;
    }
    if ((!texts) || (texts.length === 0)) {
        callback([]);
        return;
    }
    try {
        Commander.createEvent('kyukanaConvert', JSON.stringify({ 'texts': texts }), function(result) {
            var arr = null;
            try {
                arr = JSON.parse('' + result);
            } catch (e) {
                arr = null;
            }
            if ((arr) && (arr.length === texts.length)) {
                callback(arr);
            } else {
                callback(null);
            }
        }, function(err) {
            callback(null);
        });
    } catch (e) {
        callback(null);
    }
};

// visible text of an XHTML document, without <rt>/<rp> (ruby readings) and scripts
RB.Kyukana.extractText = function(raw) {
    if (!raw) {
        return '';
    }
    var text = '';
    try {
        var doc = new DOMParser().parseFromString(raw, 'text/html');
        if ((doc) && (doc.body)) {
            var drop = doc.body.querySelectorAll('rt, rp, script, style');
            for (var i = 0; i < drop.length; i++) {
                if (drop[i].parentNode) {
                    drop[i].parentNode.removeChild(drop[i]);
                }
            }
            text = doc.body.textContent || '';
        }
    } catch (e) {
        text = '';
    }
    return text.replace(/\s+/g, ' ').trim();
};

// collect up to maxChars of text from the given documents (in reading order)
RB.Kyukana.collectSample = function(baseDir, hrefs, maxChars) {
    var parts = [];
    var total = 0;
    var seen  = {};
    for (var i = 0; (i < hrefs.length) && (total < maxChars); i++) {
        var href = RB.Utilities.splitHref(hrefs[i] || '')[0];
        if ((!href) || (seen[href])) {
            continue;
        }
        seen[href] = true;
        var raw = null;
        try {
            raw = RB.Utilities.loadTextFile(RB.App.joinPaths([ baseDir, href ]));
        } catch (e) {
            raw = null;
        }
        if (!raw) {
            continue;
        }
        var t = RB.Kyukana.extractText(raw);
        if (!t) {
            continue;
        }
        parts.push(t);
        total += t.length + 1;
    }
    return parts.join(' ').substring(0, maxChars);
};
