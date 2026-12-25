//
//            _           _            _ 
//           (_)         | |          | |
//  _ __ ___  _ _ __  ___| |_ _ __ ___| |
// | '_ ` _ \| | '_ \/ __| __| '__/ _ \ |
// | | | | | | | | | \__ \ |_| | |  __/ |
// |_| |_| |_|_|_| |_|___/\__|_|  \___|_|
//
// Text-to-speech read aloud for EPUB chapters without Media Overlays.
//
// RB.EPUBReader.TTSText splits the rendered chapter into sentences, wrapping
// each one in <span> elements, and RB.EPUBReader.TTSRenderer plays them with
// the native "Tts" plugin. TTSRenderer exposes the same interface and fires
// the same callbacks as RB.EPUBReader.MediaOverlaysRenderer, so EPUBRenderer
// and the reader UI (footer, slider, highlight, auto scroll, next chapter,
// reading position) work unchanged.
//

// namespace
var RB = RB || {};
RB.EPUBReader = RB.EPUBReader || {};


// SKIPPABLE STRUCTURES
//
// Page numbers, notes, note references, sidebars and producer notes are not
// read aloud (neither by Media Overlays nor by TTS), each kind according to
// its own setting. They are recognized by epub:type (EPUB 3 Media Overlays
// skippability; any vocabulary prefix such as "z3998:" is ignored) or by the
// DPUB-ARIA role.
//
// categories = { 'pagebreak': true, 'note': false, ... } (the kinds to skip);
// when omitted, every kind is skipped.
RB.EPUBReader.Skippable = {
    OPS_NS: 'http://www.idpf.org/2007/ops',
    // epub:type -> category
    TYPES:  { 'pagebreak': 'pagebreak',
              'noteref': 'noteref', 'annoref': 'noteref',
              'note': 'note', 'footnote': 'note', 'endnote': 'note', 'rearnote': 'note',
              'footnotes': 'note', 'endnotes': 'note', 'rearnotes': 'note', 'annotation': 'note',
              'sidebar': 'sidebar', 'marginalia': 'sidebar', 'practice': 'sidebar', 'help': 'sidebar',
              'production': 'prodnote' },
    // DPUB-ARIA role -> category
    ROLES:  { 'doc-pagebreak': 'pagebreak', 'doc-noteref': 'noteref',
              'doc-footnote': 'note', 'doc-endnote': 'note', 'doc-endnotes': 'note' },
    CATEGORIES: [ 'pagebreak', 'note', 'noteref', 'sidebar', 'prodnote' ],

    // at least one kind is skipped
    anyEnabled: function(categories) {
        var S = RB.EPUBReader.Skippable;
        if (!categories) {
            return false;
        }
        for (var i = 0; i < S.CATEGORIES.length; i++) {
            if (categories[S.CATEGORIES[i]] === true) {
                return true;
            }
        }
        return false;
    },

    isEnabled: function(category, categories) {
        return (!!category) && ((!categories) || (categories[category] === true));
    },

    // types: epub:type values separated by spaces
    isSkippableTypes: function(types, categories) {
        var S = RB.EPUBReader.Skippable;
        if (!types) {
            return false;
        }
        var list = String(types).split(/\s+/);
        for (var i = 0; i < list.length; i++) {
            var t = list[i].toLowerCase();
            var colon = t.lastIndexOf(':');
            if (colon > -1) {
                t = t.substring(colon + 1);
            }
            if ((S.TYPES.hasOwnProperty(t)) && (S.isEnabled(S.TYPES[t], categories))) {
                return true;
            }
        }
        return false;
    },

    isSkippableElement: function(el, categories) {
        var S = RB.EPUBReader.Skippable;
        if ((!el) || (el.nodeType !== 1) || (!el.getAttribute)) {
            return false;
        }
        var types = (el.getAttributeNS) ? el.getAttributeNS(S.OPS_NS, 'type') : null;
        if (!types) {
            types = el.getAttribute('epub:type');
        }
        if (S.isSkippableTypes(types, categories)) {
            return true;
        }
        var role = el.getAttribute('role');
        if (role) {
            var roles = role.toLowerCase().split(/\s+/);
            for (var i = 0; i < roles.length; i++) {
                if ((S.ROLES.hasOwnProperty(roles[i])) && (S.isEnabled(S.ROLES[roles[i]], categories))) {
                    return true;
                }
            }
        }
        return false;
    },

    // the element or one of its ancestors is skippable
    isInSkippable: function(el, categories) {
        for (var e = el; (e) && (e.nodeType === 1); e = e.parentNode) {
            if (RB.EPUBReader.Skippable.isSkippableElement(e, categories)) {
                return true;
            }
        }
        return false;
    },

    findByID: function(doc, id) {
        if ((!doc) || (!id)) {
            return null;
        }
        var el = (doc.getElementById) ? doc.getElementById(id) : null;
        if (!el) {
            try {
                el = doc.querySelector('[id="' + String(id).replace(/["\\]/g, '\\$&') + '"]');
            } catch (e) {
                el = null;
            }
        }
        return el;
    },

    // the Media Overlays fragments of an asset without the skippable ones:
    // skippable <par>/<seq> in the SMIL, or skippable target in the XHTML
    filterMO: function(data, ids, doc, categories) {
        var S = RB.EPUBReader.Skippable;
        var out = { 'data': [], 'ids': [] };
        for (var i = 0; i < data.length; i++) {
            var skip = S.isSkippableTypes(data[i].epub_type, categories);
            if ((!skip) && (ids[i])) {
                skip = S.isInSkippable(S.findByID(doc, ids[i]), categories);
            }
            if (!skip) {
                out.data.push(data[i]);
                out.ids.push(ids[i]);
            }
        }
        return out;
    }
};


// SENTENCES
//
// Each sentence gets the id "rb-tts-N" (N in document order, stable for a
// given chapter, so that a saved position can be restored). A sentence may
// span several inline elements: all its <span> pieces have the class
// "rb-tts-N", the first one has the id "rb-tts-N" and the others "rb-tts-N-K".
RB.EPUBReader.TTSText = {
    ID_PREFIX:       'rb-tts-',
    // never spoken nor wrapped
    SKIP_TAGS:       { 'rt': 1, 'rp': 1, 'script': 1, 'style': 1, 'noscript': 1, 'svg': 1, 'math': 1, 'head': 1, 'title': 1, 'meta': 1, 'link': 1 },
    // a new sentence starts at the beginning and at the end of these
    BLOCK_TAGS:      { 'address': 1, 'article': 1, 'aside': 1, 'blockquote': 1, 'body': 1, 'caption': 1, 'dd': 1, 'div': 1, 'dl': 1, 'dt': 1,
                       'figcaption': 1, 'figure': 1, 'footer': 1, 'h1': 1, 'h2': 1, 'h3': 1, 'h4': 1, 'h5': 1, 'h6': 1, 'header': 1, 'hr': 1,
                       'li': 1, 'nav': 1, 'ol': 1, 'p': 1, 'pre': 1, 'section': 1, 'table': 1, 'td': 1, 'th': 1, 'tr': 1, 'ul': 1, 'img': 1 },
    // characters that end a sentence
    TERMINATORS:     '\u3002\uff0e\uff01\uff1f!?\u203c\u2047\u2048\u2049',
    // closing characters kept with the sentence they follow
    CLOSERS:         '\u300d\u300f\uff09)\]\u3011\u3015\u3009\u300b"\'\u2019\u201d',
    // soft break (after this length, at a comma) and hard break
    SOFT_LENGTH:     160,
    HARD_LENGTH:     400,

    isWordChar: function(s) {
        return /[0-9A-Za-z\u00c0-\u024f\u0370-\u03ff\u0400-\u04ff\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff\uff10-\uff19\uff21-\uff5a\uac00-\ud7af]/.test(s);
    },

    // spoken text of a <ruby>: the reading (<rt>), or the base text if no reading
    rubyText: function(ruby) {
        var rts = ruby.getElementsByTagName('rt');
        var reading = '';
        for (var i = 0; i < rts.length; i++) {
            reading += rts[i].textContent;
        }
        reading = reading.trim();
        if (reading.length > 0) {
            return reading;
        }
        var base = '';
        var walk = function(n) {
            for (var c = n.firstChild; c; c = c.nextSibling) {
                if (c.nodeType === 3) {
                    base += c.nodeValue;
                } else if ((c.nodeType === 1) && (!RB.EPUBReader.TTSText.SKIP_TAGS[c.tagName.toLowerCase()])) {
                    walk(c);
                }
            }
        };
        walk(ruby);
        return base;
    },

    // display text of a <ruby>: base(reading), e.g. 漢字(かんじ)
    rubyDisplay: function(ruby) {
        var T = RB.EPUBReader.TTSText;
        var base = '';
        var rts = ruby.getElementsByTagName('rt');
        var reading = '';
        for (var i = 0; i < rts.length; i++) {
            reading += rts[i].textContent;
        }
        reading = reading.replace(/\s+/g, ' ').trim();
        var walk = function(n) {
            for (var c = n.firstChild; c; c = c.nextSibling) {
                if (c.nodeType === 3) {
                    base += c.nodeValue;
                } else if (c.nodeType === 1) {
                    var tag = c.tagName.toLowerCase();
                    if ((tag === 'rt') || (tag === 'rp') || T.SKIP_TAGS[tag]) {
                        continue;
                    }
                    walk(c);
                }
            }
        };
        walk(ruby);
        base = base.replace(/\s+/g, ' ').trim();
        if (reading.length === 0) {
            return base;
        }
        if (base.length === 0) {
            return reading;
        }
        return base + '(' + reading + ')';
    },

    // visible text of a DOM element, with <ruby> as base(reading)
    displayText: function(node) {
        if (!node) {
            return '';
        }
        var T = RB.EPUBReader.TTSText;
        var out = '';
        var walk = function(n) {
            for (var c = n.firstChild; c; c = c.nextSibling) {
                if (c.nodeType === 3) {
                    out += c.nodeValue;
                } else if (c.nodeType === 1) {
                    var tag = c.tagName.toLowerCase();
                    if ((tag === 'rt') || (tag === 'rp') || T.SKIP_TAGS[tag]) {
                        continue;
                    }
                    if (tag === 'ruby') {
                        out += ' ' + T.rubyDisplay(c) + ' ';
                        continue;
                    }
                    if (tag === 'br') {
                        out += ' ';
                        continue;
                    }
                    walk(c);
                }
            }
        };
        walk(node);
        return out.replace(/\s+/g, ' ').trim();
    },

    // collect text nodes, <ruby> atoms and boundaries in document order
    collectAtoms: function(root, skipCategories) {
        var atoms = [];
        var T = RB.EPUBReader.TTSText;
        var walk = function(node) {
            for (var c = node.firstChild; c; c = c.nextSibling) {
                if (c.nodeType === 3) {
                    if (c.nodeValue.length > 0) {
                        atoms.push({ 'kind': 'text', 'node': c });
                    }
                } else if (c.nodeType === 1) {
                    var tag = c.tagName.toLowerCase();
                    if (T.SKIP_TAGS[tag]) {
                        continue;
                    }
                    if ((skipCategories) && (RB.EPUBReader.Skippable.isSkippableElement(c, skipCategories))) {
                        // page number, note... : not read; a block (e.g. a note) ends the
                        // sentence, an inline one (e.g. a note reference) does not
                        if (T.BLOCK_TAGS[tag]) {
                            atoms.push({ 'kind': 'break' });
                        }
                        continue;
                    }
                    if (tag === 'ruby') {
                        atoms.push({ 'kind': 'ruby', 'node': c });
                        continue;
                    }
                    if (tag === 'br') {
                        atoms.push({ 'kind': 'break' });
                        continue;
                    }
                    var block = T.BLOCK_TAGS[tag];
                    if (block) {
                        atoms.push({ 'kind': 'break' });
                    }
                    walk(c);
                    if (block) {
                        atoms.push({ 'kind': 'break' });
                    }
                }
            }
        };
        walk(root);
        return atoms;
    },

    // split the content of root into sentences, wrap them, and return
    // [ { 'id': 'rb-tts-N', 'text': spoken text, 'sourceText': displayed text } ]
    // skipCategories: the kinds of skippable structures not to read (null: read everything)
    prepare: function(root, skipCategories) {
        var T = RB.EPUBReader.TTSText;
        if (!root) {
            return [];
        }
        var atoms = T.collectAtoms(root, (RB.EPUBReader.Skippable.anyEnabled(skipCategories)) ? skipCategories : null);

        // build sentences as lists of pieces
        var sentences = [];
        var current = null;
        var closeSentence = function() {
            if ((current) && (current.pieces.length > 0)) {
                sentences.push(current);
            }
            current = null;
        };
        var open = function() {
            if (!current) {
                current = { 'pieces': [], 'text': '', 'display': '' };
            }
        };
        for (var a = 0; a < atoms.length; a++) {
            var atom = atoms[a];
            if (atom.kind === 'break') {
                closeSentence();
                continue;
            }
            if (atom.kind === 'ruby') {
                open();
                current.pieces.push({ 'kind': 'ruby', 'node': atom.node });
                current.text += T.rubyText(atom.node);
                current.display += T.rubyDisplay(atom.node);
                continue;
            }
            // text node: cut after terminators (and the closers that follow)
            var text = atom.node.nodeValue;
            var start = 0;
            var pendingBreak = false;
            for (var i = 0; i < text.length; i++) {
                var ch = text.charAt(i);
                var next = (i + 1 < text.length) ? text.charAt(i + 1) : '';
                if (T.TERMINATORS.indexOf(ch) > -1) {
                    pendingBreak = true;
                } else if ((ch === '.') && ((next === '') || /\s/.test(next))) {
                    pendingBreak = true;
                } else if ((ch === '\u3001') || (ch === ',')) {
                    var length = (current ? current.text.length : 0) + (i + 1 - start);
                    if (length >= T.SOFT_LENGTH) {
                        pendingBreak = true;
                    }
                }
                if ((!pendingBreak) && (current) && (current.text.length + (i + 1 - start) >= T.HARD_LENGTH)) {
                    pendingBreak = true;
                }
                if ((pendingBreak) && ((next === '') || (T.CLOSERS.indexOf(next) === -1))) {
                    open();
                    current.pieces.push({ 'kind': 'text', 'node': atom.node, 'start': start, 'end': i + 1 });
                    current.text += text.substring(start, i + 1);
                    current.display += text.substring(start, i + 1);
                    closeSentence();
                    start = i + 1;
                    pendingBreak = false;
                }
            }
            if (start < text.length) {
                open();
                current.pieces.push({ 'kind': 'text', 'node': atom.node, 'start': start, 'end': text.length });
                current.text += text.substring(start);
                current.display += text.substring(start);
            }
        }
        closeSentence();

        // keep the sentences that have something to say, and number them
        var fragments = [];
        var byNode = [];   // text node -> [ { start, end, id, k } ]
        var rubies = [];   // [ { node, id, k } ]
        for (var s = 0; s < sentences.length; s++) {
            var spoken = sentences[s].text.replace(/\s+/g, ' ').trim();
            if (!T.isWordChar(spoken)) {
                continue;
            }
            var id = T.ID_PREFIX + fragments.length;
            var display = sentences[s].display.replace(/\s+/g, ' ').trim();
            fragments.push({ 'id': id, 'text': spoken, 'sourceText': display });
            var pieces = sentences[s].pieces;
            for (var p = 0; p < pieces.length; p++) {
                var piece = pieces[p];
                if (piece.kind === 'ruby') {
                    rubies.push({ 'node': piece.node, 'id': id, 'k': p });
                } else {
                    var list = null;
                    for (var b = 0; b < byNode.length; b++) {
                        if (byNode[b].node === piece.node) {
                            list = byNode[b].segments;
                            break;
                        }
                    }
                    if (!list) {
                        list = [];
                        byNode.push({ 'node': piece.node, 'segments': list });
                    }
                    list.push({ 'start': piece.start, 'end': piece.end, 'id': id, 'k': p });
                }
            }
        }

        // wrap the pieces
        var makeSpan = function(id, k) {
            var span = document.createElement('span');
            span.className = id;
            span.id = (k === 0) ? id : (id + '-' + k);
            return span;
        };
        for (var n = 0; n < byNode.length; n++) {
            var node = byNode[n].node;
            var value = node.nodeValue;
            var segments = byNode[n].segments;
            var df = document.createDocumentFragment();
            var pos = 0;
            for (var g = 0; g < segments.length; g++) {
                var seg = segments[g];
                if (seg.start > pos) {
                    df.appendChild(document.createTextNode(value.substring(pos, seg.start)));
                }
                var span = makeSpan(seg.id, seg.k);
                span.appendChild(document.createTextNode(value.substring(seg.start, seg.end)));
                df.appendChild(span);
                pos = seg.end;
            }
            if (pos < value.length) {
                df.appendChild(document.createTextNode(value.substring(pos)));
            }
            node.parentNode.replaceChild(df, node);
        }
        for (var r = 0; r < rubies.length; r++) {
            var ruby = rubies[r].node;
            var wrapper = makeSpan(rubies[r].id, rubies[r].k);
            ruby.parentNode.insertBefore(wrapper, ruby);
            wrapper.appendChild(ruby);
        }
        return fragments;
    },

    // "rb-tts-12-3" (a continuation piece) => "rb-tts-12"
    normalizeID: function(id) {
        if ((typeof id === 'string') && (id.indexOf(RB.EPUBReader.TTSText.ID_PREFIX) === 0)) {
            var m = /^(rb-tts-\d+)/.exec(id);
            if (m) {
                return m[1];
            }
        }
        return id;
    }
};


// TTS RENDERER
//
// fragments = [ { id, text, sourceText } ] from RB.EPUBReader.TTSText.prepare()
// lang      = BCP 47 language of the book (e.g. 'ja', 'en-US')
// options   = the MediaOverlaysRenderer options (moStateChangedCallback, ...)
// meta      = { title, artist } shown in the notification / lock screen
//
// The reading itself is done natively by the TtsPlayer of the PlaybackService
// (MediaSession): the notification and media buttons can play, pause and move
// between sentences, and this renderer follows the "tts" events.
//
RB.EPUBReader.TTSRenderer = function(fragments, lang, options, meta) {
    var _this        = this;
    var _fragments   = fragments || [];
    var _lang        = lang || '';
    var _options     = options || {};
    var _meta        = meta || {};
    var _ids         = [];
    var _state       = 'created'; // created => initialized => playing/paused/stopped/completed => destroyed

    var _currentMOID    = null;
    var _currentMOIndex = null;
    var _session        = 0;     // events of an older speak() are ignored
    var _wallClock      = null;

    var _linear         = [];    // [ { begin, end } ] estimated, in seconds at speed 1.0
    var _moMap          = {};    // second -> fragment index
    var _totalTime      = 0;

    var _volume              = 1.0;
    var _playbackSpeed       = 1.0;
    var _applyHighlight      = true;
    var _activeClass         = null;
    var _pausedClass         = null;
    var _playbackActiveClass = null;
    var _sourceWrapperID     = _options['sourceWrapperID'] || null;
    var _moTimerCallback     = _options['moTimerCallback'] || null;

    // reading speed estimate, characters per second at 1.0
    var _cps = (/^(ja|zh|ko)/i.test(_lang)) ? 7.0 : 14.0;

    var _listener = null;

    this.initialize = function() {
        for (var i = 0; i < _fragments.length; i++) {
            _ids.push(_fragments[i].id);
            var d = Math.max(1, _fragments[i].text.length / _cps);
            var b = _totalTime;
            var e = b + d;
            _linear.push({ 'begin': b, 'end': e });
            for (var j = Math.ceil(b); j < e; j++) {
                _moMap[j] = i;
            }
            _totalTime = e;
        }
        _wallClock = new RB.App.WallClock(0, _playbackSpeed, _moTimerCallback, 1, false);
        if (RB.EPUBReader.TTSRenderer.getEngine()) {
            _listener = RB.EPUBReader.TTSRenderer.getEngine().addListener('tts', function(ev) {
                _this.onNativeEvent(ev);
            });
        }
        _state = 'initialized';
    };

    // ---- native ----------------------------------------------------------

    // Android: the native Tts plugin (MediaSession); browser: the Web Speech API
    var nativeTts = function() {
        return RB.EPUBReader.TTSRenderer.getEngine();
    };

    var nativePause = function() {
        var tts = nativeTts();
        if (tts) {
            tts.pause().catch(function() {});
        }
    };

    var nativeStop = function() {
        _session++;
        var tts = nativeTts();
        if (tts) {
            tts.stop().catch(function() {});
        }
    };

    // speak from the current fragment to the end of the chapter
    var nativeSpeakFromCurrent = function() {
        var tts = nativeTts();
        if (!tts) {
            _this.onError('text-to-speech is not available');
            return;
        }
        _session++;
        var session = _session;
        var utterances = [];
        for (var i = _currentMOIndex; i < _fragments.length; i++) {
            utterances.push({ 'id': session + ':' + _fragments[i].id, 'text': _fragments[i].text });
        }
        tts.speak({
            'utterances':     utterances,
            'lang':           _lang,
            'rate':           _playbackSpeed,
            'volume':         _volume,
            'title':          _meta['title']  || '',
            'artist':         _meta['artist'] || '',
            'charsPerSecond': _cps
        }).catch(function(err) {
            if (session === _session) {
                _this.onError(err);
            }
        });
    };

    // index of a sentence id "<session>:<fragment id>" of the current session, or -1
    var indexOfEventID = function(eventID) {
        if (typeof eventID !== 'string') {
            return -1;
        }
        var colon = eventID.indexOf(':');
        if ((colon < 0) || (parseInt(eventID.substring(0, colon), 10) !== _session)) {
            return -1; // from an older speak()
        }
        return _ids.indexOf(eventID.substring(colon + 1));
    };

    this.onNativeEvent = function(ev) {
        if ((!ev) || (_state === 'destroyed')) {
            return;
        }
        if (ev.type === 'language') {
            if (!RB.EPUBReader.TTSRenderer.warnedLanguage) {
                RB.EPUBReader.TTSRenderer.warnedLanguage = true;
                RB.App.message('The text-to-speech engine has no voice for this language (' + ev.lang + '). Install one in the system settings.', RB.App.MessageSeverityEnum.INFO);
            }
            return;
        }
        if (ev.type === 'fatal') {
            this.onError(ev.message);
            return;
        }
        var index = indexOfEventID(ev.id);
        if (index < 0) {
            return;
        }
        if (ev.type === 'start') {
            // also when moved from the notification (next / previous / seek)
            if (index !== _currentMOIndex) {
                this.setCurrent(index, true);
            }
        } else if (ev.type === 'state') {
            if ((ev.playing) && (_state !== 'playing')) {
                // resumed from the notification / a media button
                _state = 'playing';
                if (_wallClock) {
                    _wallClock.start();
                }
                this.updateCurrentMO();
                fireState();
            } else if ((!ev.playing) && (_state === 'playing')) {
                // paused from the notification, by a phone call, headphones unplugged...
                this.mirrorPause();
            }
        } else if (ev.type === 'ended') {
            if ((_state === 'playing') || (_state === 'paused')) {
                this.onCompletedMO();
            }
        }
    };

    // show the paused state, without calling the native side
    this.mirrorPause = function() {
        _state = 'paused';
        if ((_wallClock) && (_currentMOIndex !== null)) {
            _wallClock.pause();
            _wallClock.setPosition(_linear[_currentMOIndex].begin, false);
        }
        if ((_moTimerCallback) && (_currentMOIndex !== null)) {
            _moTimerCallback(_linear[_currentMOIndex].begin);
        }
        this.updateCurrentMO();
        fireState();
    };

    this.onError = function(err) {
        this.stop();
        RB.App.message('Text-to-speech failed: ' + err, RB.App.MessageSeverityEnum.ERROR);
    };

    // ---- state -------------------------------------------------------------

    this.getState = function() {
        return _state;
    };

    this.currentStateIsNotReady = function() {
        return (_state === 'created') || (_state === 'destroyed') || (_fragments.length === 0);
    };

    var fireState = function() {
        if (_options['moStateChangedCallback']) {
            _options['moStateChangedCallback'](_state);
        }
    };

    // make index the current fragment (highlight, clock, callbacks)
    this.setCurrent = function(index, fromPrevious) {
        this.removeCurrentMO();
        _currentMOIndex = index;
        _currentMOID    = _ids[index];
        if (_wallClock) {
            _wallClock.setPosition(_linear[index].begin, (_state === 'playing'));
        }
        if (_moTimerCallback) {
            _moTimerCallback(_linear[index].begin);
        }
        this.updateCurrentMO();
        if (_options['moActiveFragmentChangedCallback']) {
            _options['moActiveFragmentChangedCallback'](_currentMOID, fromPrevious);
        }
    };

    this.onCompletedMO = function() {
        if ((_state !== 'completed') && (_state !== 'destroyed')) {
            _state = 'completed';
            this.stop();
            if (_options['moCompletedCallback']) {
                _options['moCompletedCallback']();
            }
        }
    };

    this.stop = function() {
        nativeStop();
        if (_state !== 'destroyed') {
            _state = 'stopped';
        }
        if (_wallClock) {
            _wallClock.pause();
        }
        this.removeCurrentMO();
        _currentMOID    = null;
        _currentMOIndex = null;
        fireState();
    };

    this.play = function() {
        if (this.currentStateIsNotReady()) {
            return;
        }
        if (_state === 'playing') {
            return;
        }
        if (_currentMOIndex === null) {
            this.setCurrent(0, false);
        }
        _state = 'playing';
        nativeSpeakFromCurrent();
        if (_wallClock) {
            _wallClock.start();
        }
        this.updateCurrentMO();
        fireState();
    };

    // TTS cannot pause in the middle of a sentence: stop, and resume from its beginning
    this.pause = function() {
        if (_state !== 'playing') {
            return;
        }
        nativePause();
        this.mirrorPause();
    };

    this.playPause = function() {
        if ((_state === 'stopped') && (_currentMOID === null)) {
            this.playFromMOFragment(null, true);
        } else if (_state === 'playing') {
            this.pause();
        } else {
            this.play();
        }
    };

    // ---- navigation ----------------------------------------------------------

    this.getMOMap = function() {
        if (this.currentStateIsNotReady()) {
            return null;
        }
        return _moMap;
    };

    this.getLinearizedMODuration = function() {
        if (this.currentStateIsNotReady()) {
            return null;
        }
        return _totalTime;
    };

    this.isMOID = function(s) {
        if (this.currentStateIsNotReady()) {
            return false;
        }
        return (_ids.indexOf(RB.EPUBReader.TTSText.normalizeID(s)) > -1);
    };

    this.goToPreviousMO = function() {
        if (_currentMOID === null) {
            this.playFromMOFragment(null, true);
        } else {
            this.playFromMOFragment(_ids[Math.max(0, _currentMOIndex - 1)], true);
        }
    };

    this.goToNextMO = function() {
        if (_currentMOID === null) {
            this.playFromMOFragment(null, true);
        } else if (_currentMOIndex + 1 >= _ids.length) {
            this.onCompletedMO();
        } else {
            this.playFromMOFragment(_ids[_currentMOIndex + 1], true);
        }
    };

    this.getMOAtSecondStart = function(second) {
        if (second !== null) {
            var index = _moMap[second];
            if ((index !== undefined) && (_linear[index])) {
                return Math.floor(_linear[index].begin);
            }
        }
        return null;
    };

    this.goToMOAtSecond = function(second) {
        if (second !== null) {
            var index = _moMap[second];
            if ((index !== undefined) && (index !== _currentMOIndex)) {
                this.playFromMOFragment(_ids[index], true);
            }
        }
    };

    this.playFromMOFragment = function(moID, playImmediately, fromPrevious) {
        if (this.currentStateIsNotReady()) {
            return;
        }
        if ((moID === null) || (moID === undefined)) {
            moID = _ids[0];
            fromPrevious = false;
        }
        moID = RB.EPUBReader.TTSText.normalizeID(moID);
        if (_currentMOID === moID) {
            this.playPause();
            return;
        }
        var index = _ids.indexOf(moID);
        if (index < 0) {
            return;
        }
        var wasPlaying = (_state === 'playing');
        if (wasPlaying) {
            nativeStop();
        }
        if (!wasPlaying) {
            _state = 'stopped';
        }
        this.setCurrent(index, fromPrevious);
        if ((playImmediately) || (wasPlaying)) {
            _state = 'paused';
            this.play();
        } else {
            fireState();
        }
    };

    this.getMOData = function(index) {
        return _fragments[index] || null;
    };

    this.getCurrentMOID = function() {
        return _currentMOID;
    };

    // current sentence for the proofreading log (producer mode), or null
    this.getPlaybackLocation = function() {
        if ((_currentMOIndex === null) || (_currentMOIndex === undefined) || (_currentMOIndex < 0) || (_currentMOIndex >= _fragments.length)) {
            return null;
        }
        var f    = _fragments[_currentMOIndex] || {};
        var prev = (_currentMOIndex > 0) ? _fragments[_currentMOIndex - 1] : null;
        var next = (_currentMOIndex + 1 < _fragments.length) ? _fragments[_currentMOIndex + 1] : null;
        return {
            'mode':       'tts',
            'id':         _currentMOID || f.id || null,
            'index':      _currentMOIndex,
            'text':       f.text || '',
            'sourceText': ((f.sourceText) && (f.sourceText !== f.text)) ? f.sourceText : null,
            'prevText':   (prev && prev.text) ? prev.text : null,
            'nextText':   (next && next.text) ? next.text : null,
            'audio':      null
        };
    };

    // read the current sentence again from its beginning
    this.repeatCurrent = function() {
        if (this.currentStateIsNotReady() || (_currentMOIndex === null)) {
            return false;
        }
        if (_state === 'playing') {
            nativeSpeakFromCurrent();
            if (_wallClock) {
                _wallClock.setPosition(_linear[_currentMOIndex].begin, true);
            }
            return true;
        }
        if ((_state === 'paused') || (_state === 'stopped')) {
            this.play();
            return true;
        }
        return false;
    };

    // ---- highlight -------------------------------------------------------------

    var forEachPiece = function(id, fn) {
        if (!id) {
            return;
        }
        var pieces = document.getElementsByClassName(id);
        for (var i = 0; i < pieces.length; i++) {
            fn(pieces[i]);
        }
    };

    this.removeCurrentMO = function() {
        forEachPiece(_currentMOID, function(el) {
            if (_activeClass) {
                el.classList.remove(_activeClass);
            }
            if (_pausedClass) {
                el.classList.remove(_pausedClass);
            }
        });
    };

    this.updateCurrentMO = function() {
        this.removeCurrentMO();
        if (_applyHighlight) {
            var cls = null;
            if (_state === 'playing') {
                cls = _activeClass;
            } else if (_state === 'paused') {
                cls = _pausedClass;
            }
            if (cls) {
                forEachPiece(_currentMOID, function(el) {
                    el.classList.add(cls);
                });
            }
        }
        if ((_playbackActiveClass) && (_sourceWrapperID)) {
            if ((_applyHighlight) && (_state === 'playing')) {
                RB.UI.addClass(_sourceWrapperID, _playbackActiveClass);
            } else {
                RB.UI.removeClass(_sourceWrapperID, _playbackActiveClass);
            }
        }
    };

    this.setApplyHighlight = function(value) {
        this.removeCurrentMO();
        _applyHighlight = value;
        this.updateCurrentMO();
    };

    this.setHighlightClasses = function(values) {
        this.removeCurrentMO();
        _activeClass         = values['activeClass'];
        _pausedClass         = values['pausedClass'];
        _playbackActiveClass = values['playbackActiveClass'];
        this.updateCurrentMO();
    };

    // ---- volume / speed ----------------------------------------------------------

    // restart the current sentence so that the engine uses the new value
    var restartIfPlaying = function() {
        if (_state === 'playing') {
            nativeSpeakFromCurrent();
            if (_wallClock) {
                _wallClock.setPosition(_linear[_currentMOIndex].begin, true);
            }
        }
    };

    this.setVolume = function(value) {
        if (_volume !== value) {
            _volume = value;
            restartIfPlaying();
        }
    };

    this.setPlaybackSpeed = function(value) {
        if (_playbackSpeed !== value) {
            _playbackSpeed = value;
            if (_wallClock) {
                _wallClock.setPlaybackSpeed(_playbackSpeed, false);
            }
            restartIfPlaying();
        }
    };

    this.destroy = function() {
        this.stop();
        if ((_listener) && (_listener.then)) {
            _listener.then(function(h) {
                if (h) {
                    h.remove();
                }
            });
        } else if ((_listener) && (_listener.remove)) {
            _listener.remove();
        }
        _listener = null;
        if (_wallClock) {
            _wallClock.clear();
        }
        _state = 'destroyed';
    };

    this.initialize();
};
RB.EPUBReader.TTSRenderer.warnedLanguage = false;

// the text-to-speech engine: the native plugin on Android, else the browser one
RB.EPUBReader.TTSRenderer.getEngine = function() {
    if ((window.Capacitor) && (Capacitor.Plugins) && (Capacitor.Plugins.Tts)) {
        return Capacitor.Plugins.Tts;
    }
    if (RB.EPUBReader.BrowserTts.isAvailable()) {
        return RB.EPUBReader.BrowserTts;
    }
    return null;
};


// BROWSER TTS
//
// The Web Speech API (speechSynthesis) behind the same interface and events as
// the native Tts plugin, for the web app on Windows/PC:
//   speak({utterances: [{id, text}], lang, rate, volume}) reads them one after
//   the other; pause() stops (the next speak() starts again from a sentence);
//   stop(); addListener('tts', callback) with the events
//   {type: 'start', id} / {type: 'state', playing, id} / {type: 'ended', id} /
//   {type: 'language', lang}.
// The sentences are spoken one utterance each: long utterances are cut by some
// browsers (Chrome stops after about 15 seconds).
RB.EPUBReader.BrowserTts = (function() {
    var listeners = [];
    var queue     = [];
    var index     = 0;
    var token     = 0;
    var playing   = false;
    var options   = {};
    var voice     = null;

    var synth = function() {
        return ((typeof window !== 'undefined') && (window.speechSynthesis)) ? window.speechSynthesis : null;
    };

    // events are asynchronous, as from the native plugin
    var emit = function(ev) {
        window.setTimeout(function() {
            var list = listeners.slice();
            for (var i = 0; i < list.length; i++) {
                try {
                    list[i](ev);
                } catch (e) {
                    // nop
                }
            }
        }, 0);
    };

    var currentID = function() {
        return ((index >= 0) && (index < queue.length)) ? queue[index].id : null;
    };

    // the voices are loaded asynchronously by some browsers
    var voices = function() {
        return new Promise(function(resolve) {
            var s = synth();
            var v = s.getVoices();
            if ((v) && (v.length > 0)) {
                resolve(v);
                return;
            }
            var done = false;
            var finish = function() {
                if (!done) {
                    done = true;
                    resolve(s.getVoices() || []);
                }
            };
            s.addEventListener('voiceschanged', finish, { 'once': true });
            window.setTimeout(finish, 1500);
        });
    };

    // a voice for the language: exact match, then the same primary language;
    // local voices first (they work offline)
    var pickVoice = function(list, lang) {
        if (!lang) {
            return null;
        }
        var l = lang.toLowerCase();
        var primary = l.split('-')[0];
        var exact = [], same = [];
        for (var i = 0; i < list.length; i++) {
            var vl = (list[i].lang || '').toLowerCase().replace('_', '-');
            if (vl === l) {
                exact.push(list[i]);
            } else if (vl.split('-')[0] === primary) {
                same.push(list[i]);
            }
        }
        var candidates = (exact.length > 0) ? exact : same;
        for (var j = 0; j < candidates.length; j++) {
            if (candidates[j].localService) {
                return candidates[j];
            }
        }
        return (candidates.length > 0) ? candidates[0] : null;
    };

    var speakCurrent = function(myToken) {
        if ((myToken !== token) || (!playing)) {
            return;
        }
        if (index >= queue.length) {
            playing = false;
            emit({ 'type': 'ended', 'id': (queue.length > 0) ? queue[queue.length - 1].id : null });
            return;
        }
        var item = queue[index];
        var u = new SpeechSynthesisUtterance(item.text);
        if (options.lang) {
            u.lang = options.lang;
        }
        if (voice) {
            u.voice = voice;
        }
        u.rate   = Math.max(0.1, Math.min(10, options.rate || 1));
        u.volume = Math.max(0, Math.min(1, (options.volume === undefined) ? 1 : options.volume));
        u.onstart = function() {
            if (myToken === token) {
                emit({ 'type': 'start', 'id': item.id });
            }
        };
        u.onend = function() {
            if (myToken !== token) {
                return;
            }
            index++;
            speakCurrent(myToken);
        };
        u.onerror = function(e) {
            if (myToken !== token) {
                return;
            }
            var error = (e) ? e.error : '';
            if ((error === 'interrupted') || (error === 'canceled')) {
                return;
            }
            if (error === 'not-allowed') {
                // autoplay policy: the first play needs a user gesture
                playing = false;
                emit({ 'type': 'state', 'playing': false, 'id': item.id });
                return;
            }
            // skip a sentence the engine cannot say
            index++;
            speakCurrent(myToken);
        };
        synth().speak(u);
    };

    return {
        isAvailable: function() {
            return (synth() !== null) && (typeof SpeechSynthesisUtterance !== 'undefined');
        },

        addListener: function(name, callback) {
            listeners.push(callback);
            return {
                'remove': function() {
                    var i = listeners.indexOf(callback);
                    if (i > -1) {
                        listeners.splice(i, 1);
                    }
                }
            };
        },

        speak: function(o) {
            token++;
            var myToken = token;
            synth().cancel();
            options = o || {};
            queue   = options.utterances || [];
            index   = 0;
            playing = (queue.length > 0);
            if (!playing) {
                return Promise.resolve({});
            }
            emit({ 'type': 'state', 'playing': true, 'id': currentID() });
            return voices().then(function(list) {
                voice = pickVoice(list, options.lang);
                if ((!voice) && (options.lang)) {
                    emit({ 'type': 'language', 'lang': options.lang });
                }
                // Chrome may drop a speak() right after cancel()
                window.setTimeout(function() {
                    speakCurrent(myToken);
                }, 50);
                return {};
            });
        },

        pause: function() {
            if (playing) {
                playing = false;
                token++;
                synth().cancel();
                emit({ 'type': 'state', 'playing': false, 'id': currentID() });
            }
            return Promise.resolve();
        },

        stop: function() {
            playing = false;
            token++;
            queue = [];
            index = 0;
            if (synth()) {
                synth().cancel();
            }
            return Promise.resolve();
        }
    };
})();
