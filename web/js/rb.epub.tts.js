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

    // collect text nodes, <ruby> atoms and boundaries in document order
    collectAtoms: function(root) {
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
    // [ { 'id': 'rb-tts-N', 'text': spoken text } ]
    prepare: function(root) {
        var T = RB.EPUBReader.TTSText;
        if (!root) {
            return [];
        }
        var atoms = T.collectAtoms(root);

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
                current = { 'pieces': [], 'text': '' };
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
                    closeSentence();
                    start = i + 1;
                    pendingBreak = false;
                }
            }
            if (start < text.length) {
                open();
                current.pieces.push({ 'kind': 'text', 'node': atom.node, 'start': start, 'end': text.length });
                current.text += text.substring(start);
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
            fragments.push({ 'id': id, 'text': spoken });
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
// fragments = [ { id, text } ] from RB.EPUBReader.TTSText.prepare()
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
        if ((window.Capacitor) && (Capacitor.Plugins) && (Capacitor.Plugins.Tts)) {
            _listener = Capacitor.Plugins.Tts.addListener('tts', function(ev) {
                _this.onNativeEvent(ev);
            });
        }
        _state = 'initialized';
    };

    // ---- native ----------------------------------------------------------

    var nativeTts = function() {
        if ((window.Capacitor) && (Capacitor.Plugins) && (Capacitor.Plugins.Tts)) {
            return Capacitor.Plugins.Tts;
        }
        return null;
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
