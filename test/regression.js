//
// Minstrel Windows - end-to-end regression tests
//
// Requires the Java server to be running (see run-tests.ps1) and a system
// browser (Edge or Chrome). Serves as the full smoke test for the web app
// after the Cordova / jQuery Mobile / jQuery removal and the modern UI work.
//
// Usage:
//   node regression.js [baseUrl] [shotsDir]
//   BASE_URL=http://127.0.0.1:8001 node regression.js
//
// Exit code is 0 when all checks pass, 1 otherwise.

'use strict';

const puppeteer = require('puppeteer-core');
const fs = require('fs');
const path = require('path');

const BASE = (process.env.BASE_URL || (process.argv[2] || 'http://127.0.0.1:8001')).replace(/\/+$/, '');
const SHOTS = process.argv[3] || path.join(__dirname, 'shots');

const BROWSERS = [
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
];
const EXECUTABLE = BROWSERS.find((p) => fs.existsSync(p));
if (!EXECUTABLE) {
    console.error('No supported browser (Edge/Chrome) found.');
    process.exit(1);
}

let passCount = 0;
let failCount = 0;
const failures = [];

function check(name, ok, detail) {
    if (ok) {
        passCount++;
        console.log('  PASS  ' + name + (detail ? '  (' + detail + ')' : ''));
    } else {
        failCount++;
        failures.push(name);
        console.log('  FAIL  ' + name + (detail ? '  (' + detail + ')' : ''));
    }
}

async function main() {
    if (!fs.existsSync(SHOTS)) { fs.mkdirSync(SHOTS, { recursive: true }); }
    const profile = path.join(require('os').tmpdir(), 'rb-test-' + Date.now());

    const browser = await puppeteer.launch({
        executablePath: EXECUTABLE,
        headless: 'new',
        args: ['--no-sandbox', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
            '--autoplay-policy=no-user-gesture-required', '--user-data-dir=' + profile],
    });

    const page = await browser.newPage();
    await page.setViewport({ width: 390, height: 844 });
    page.setDefaultTimeout(20000);

    const consoleErrors = [];
    const notFound = [];
    page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()); });
    page.on('pageerror', (e) => consoleErrors.push(e.message));
    page.on('dialog', (d) => d.dismiss().catch(() => {}));
    page.on('response', (r) => { if (r.status() >= 400) notFound.push(r.status() + ' ' + r.url()); });

    const safe = (fn, ...args) => page.evaluate(fn, ...args).catch((e) => ({ __err: '' + e }));

    const openLibrary = async () => {
        // cache-busting URL forces a real server load (no back-forward cache)
        await page.goto(BASE + '/index.html?t=' + Date.now(), { waitUntil: 'networkidle2' });
        await new Promise((r) => setTimeout(r, 1500));
        await page.evaluate(() => {
            localStorage.setItem('app_plugins_loaded_key', JSON.stringify({ epub: true, cbz: true, abz: true }));
            localStorage.setItem('app_plugins_loaded_changed_key', 'true');
            // producer mode (proofreading) on, so the reader toolbar is visible
            localStorage.setItem('app_producer_mode_key', 'true');
        });
        await page.reload({ waitUntil: 'networkidle2' });
        await new Promise((r) => setTimeout(r, 1500));
        // wait for the library to populate (auto-scan or refresh);
        // note: #lstItems also contains the filter row, so exclude it
        for (let i = 0; i < 15; i++) {
            const n = await safe(() => document.querySelectorAll('#lstItems li:not(.ui-listview-filter)').length);
            if (typeof n === 'number' && n > 0) { break; }
            await safe(() => { const b = document.getElementById('btnRefresh'); if (b) b.click(); });
            await new Promise((r) => setTimeout(r, 1500));
        }
        return page.evaluate(() => Array.from(document.querySelectorAll('#lstItems li:not(.ui-listview-filter)'))
            .map((li) => li.textContent.replace(/\s+/g, ' ').trim()));
    };

    const openBook = async (needle) => {
        await openLibrary();
        // wait for the target book to be rendered, then click it
        for (let i = 0; i < 15; i++) {
            const found = await safe((needle) => {
                let f = false;
                document.querySelectorAll('#lstItems li').forEach((li) => {
                    if (li.textContent.indexOf(needle) >= 0) f = true;
                });
                return f;
            }, needle);
            if (found) { break; }
            await new Promise((r) => setTimeout(r, 1000));
        }
        await safe((needle) => {
            document.querySelectorAll('#lstItems li').forEach((li) => {
                if (li.textContent.indexOf(needle) >= 0) { const a = li.querySelector('a[onclick]'); if (a) a.click(); }
            });
        }, needle);
        await new Promise((r) => setTimeout(r, 5000));
    };

    console.log('== Regression: ' + BASE + ' (' + EXECUTABLE + ') ==');
    try {

        // ---- library -------------------------------------------------
        console.log('[library]');
        const library = await openLibrary();
        check('library has items', library.length >= 1, library.length + ' item(s)');
        check('library has EPUB', library.some((t) => t.indexOf('Menestrello') >= 0 || t.indexOf('Guide') >= 0));
        check('library has CBZ', library.some((t) => t.indexOf('Comic') >= 0));
        check('library has ABZ', library.some((t) => t.indexOf('Audiobook') >= 0));

        // filter search box
        const filter = await safe(() => {
            const input = document.querySelector('#lstItems li.ui-listview-filter input');
            if (!input) return { exists: false };
            const setV = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
            setV.call(input, 'Comic');
            input.dispatchEvent(new Event('input', { bubbles: true }));
            const visible = Array.from(document.querySelectorAll('#lstItems li')).filter((li) => getComputedStyle(li).display !== 'none').length;
            return { exists: true, visibleAfterFilter: visible };
        });
        check('search box exists', filter.exists);
        check('search filters items', filter.exists && filter.visibleAfterFilter >= 1 && filter.visibleAfterFilter < library.length, 'visible=' + filter.visibleAfterFilter);

        // ---- footer / split icons ------------------------------------
        console.log('[icons]');
        const icons = await safe(() => {
            const glyph = (id) => { const el = document.getElementById(id); if (!el) return null; const i = el.querySelector('.ui-icon'); return i ? getComputedStyle(i, '::before').content : null; };
            const li = document.querySelector('#lstItems li:not(.ui-listview-filter)');
            const split = li ? li.querySelectorAll(':scope > a')[1] : null;
            return {
                refresh: glyph('btnRefresh'),
                settings: glyph('btnSettings'),
                sort: glyph('btnSort'),
                help: glyph('btnHelp'),
                split: split && split.querySelector('.ui-icon') ? getComputedStyle(split.querySelector('.ui-icon'), '::before').content : null,
            };
        });
        check('footer icons render', !!icons.refresh && !!icons.settings && !!icons.sort && !!icons.help);
        check('split button icon renders', !!icons.split);
        await page.screenshot({ path: SHOTS + '/01-library.png' });

        // ---- settings -------------------------------------------------
        console.log('[settings]');
        await page.goto(BASE + '/settings.html', { waitUntil: 'networkidle2' });
        await new Promise((r) => setTimeout(r, 2500));
        const settings = await safe(() => {
            const coll = document.getElementById('colSettingsScreen');
            const heading = coll ? coll.querySelector('.ui-collapsible-heading .ui-btn .ui-btn-inner .ui-btn-text') : null;
            const cb = document.querySelector('#inpchkToggleShowHiddenBooks');
            return {
                collapsible: !!coll,
                collapsed: coll ? coll.classList.contains('ui-collapsible-collapsed') : null,
                headingText: heading ? heading.textContent : null,
                checkboxEnhanced: cb ? !!cb.closest('.ui-checkbox') : false,
                activePage: document.querySelector('.ui-page-active') ? document.querySelector('.ui-page-active').id : null,
            };
        });
        check('settings collapsible found', settings.collapsible && settings.collapsed === true);
        check('settings heading localized (ja)', settings.headingText && settings.headingText.length > 0 && settings.headingText !== 'Screen', settings.headingText);
        check('settings checkbox enhanced', settings.checkboxEnhanced);
        check('settings page active', settings.activePage === 'settings');

        // toggle collapsible
        await safe(() => { const h = document.querySelector('#colSettingsScreen h3'); if (h) h.click(); });
        await new Promise((r) => setTimeout(r, 500));
        const expanded = await safe(() => {
            const coll = document.getElementById('colSettingsScreen');
            return coll ? !coll.classList.contains('ui-collapsible-collapsed') : false;
        });
        check('collapsible expands', expanded);

        // producer mode (proofreading) settings section
        const prodSettings = await safe(() => {
            const coll = document.getElementById('colSettingsProducer');
            if (coll) { const h = coll.querySelector('h3'); if (h) h.click(); }
            const cb = document.getElementById('inpchkToggleProducerMode');
            return {
                coll: !!coll,
                checked: cb ? cb.checked : null,
                fmtText: (document.getElementById('btnSettingsChangeProducerLogFormat') || {}).textContent || '',
                hasButtons: !!(document.getElementById('btnProducerLogExport') && document.getElementById('btnProducerLogSave') && document.getElementById('btnProducerLogDelete')),
                summary: (document.getElementById('txtProducerLogSummary') || {}).textContent || '',
                noLogs: RB.Producer.buildExport('csv') === null,
            };
        });
        check('producer settings section exists', prodSettings.coll && prodSettings.hasButtons);
        check('producer mode checkbox reflects enabled', prodSettings.checked === true);
        check('producer format shows CSV', /CSV/.test(prodSettings.fmtText), prodSettings.fmtText);
        check('producer summary shows 0 marks', /0/.test(prodSettings.summary), prodSettings.summary);
        check('producer export empty when no marks', prodSettings.noLogs);
        const prodToggle = await safe(() => {
            const cb = document.getElementById('inpchkToggleProducerMode');
            cb.click();
            const off = RB.Storage.get(RB.Storage.Keys.PRODUCER_MODE);
            cb.click();
            const on = RB.Storage.get(RB.Storage.Keys.PRODUCER_MODE);
            return { off: '' + off, on: '' + on };
        });
        check('producer mode toggles off and on', prodToggle.off === 'false' && prodToggle.on === 'true', JSON.stringify(prodToggle));
        await page.screenshot({ path: SHOTS + '/02-settings.png' });

        // footer back button navigates back
        const backBtn = await safe(() => {
            const btn = document.getElementById('btnSettingsBack');
            const b = btn ? btn.getBoundingClientRect() : null;
            return b ? { x: b.x + b.width / 2, y: b.y + b.height / 2, w: b.width, h: b.height } : null;
        });
        check('settings back button clickable', backBtn && backBtn.h >= 30, backBtn ? 'h=' + Math.round(backBtn.h) : 'missing');
        if (backBtn) {
            await page.mouse.click(backBtn.x, backBtn.y);
            await new Promise((r) => setTimeout(r, 2000));
            check('settings back navigates to library', page.url().indexOf('index.html') >= 0, page.url());
        }

        // ---- epub reader ----------------------------------------------
        console.log('[epub reader]');
        await openBook('Menestrello');
        const epub = await safe(() => ({
            url: location.pathname,
            slider: !!document.querySelector('.ui-slider-track'),
            activePage: document.querySelector('.ui-page-active') ? document.querySelector('.ui-page-active').id : null,
            text: document.body.innerText.replace(/\s+/g, ' ').trim().substring(0, 60),
        }));
        check('epub reader opens', epub.url.indexOf('epub.reader') >= 0);
        check('epub content renders', epub.text.length > 0);
        check('epub reader active page', epub.activePage === 'divReader');
        check('epub slider present', epub.slider);
        await page.screenshot({ path: SHOTS + '/03-epub-reader.png' });

        // quickbar icons + lock toggle
        await safe(() => { RB.UI.show('divFooterAll'); });
        await new Promise((r) => setTimeout(r, 300));
        const quickbar = await safe(() => {
            const g = (id) => { const el = document.getElementById(id); if (!el) return null; const i = el.querySelector('.ui-icon'); return i ? getComputedStyle(i, '::before').content : null; };
            const before = (() => { const i = document.querySelector('#btnQuickBar1 .ui-icon'); return i ? i.className : null; })();
            const btn = document.getElementById('btnQuickBar1');
            if (btn) btn.click();
            const after = (() => { const i = document.querySelector('#btnQuickBar1 .ui-icon'); return i ? i.className : null; })();
            return {
                lock: g('btnQuickBar1'),
                backward: g('btnQuickBar2'),
                listol: g('btnQuickBar3'),
                forward: g('btnQuickBar4'),
                reorder: g('btnQuickBar5'),
                lockIconBefore: before,
                lockIconAfter: after,
            };
        });
        check('quickbar 5 icons render', quickbar && quickbar.lock && quickbar.backward && quickbar.listol && quickbar.forward && quickbar.reorder);
        check('lock button toggles icon', quickbar && quickbar.lockIconBefore !== quickbar.lockIconAfter, quickbar.lockIconBefore + ' -> ' + quickbar.lockIconAfter);

        // ---- producer mode (proofreading) -----------------------------
        console.log('[producer mode]');
        const prodReader = await safe(() => {
            const tb = document.getElementById('divProducerToolbar');
            return {
                toolbarVisible: tb ? getComputedStyle(tb).display !== 'none' : false,
                speedText: (document.getElementById('txtProducerSpeed') || {}).textContent || '',
                hasAudio: (RB.EPUBReader.epubPlayer) ? RB.EPUBReader.epubPlayer.hasAudio() : false,
            };
        });
        check('producer toolbar visible in reader', prodReader.toolbarVisible && prodReader.hasAudio, JSON.stringify(prodReader));
        check('producer toolbar speed label', prodReader.speedText === '1.0×', prodReader.speedText);

        // find a TTS chapter and set the current sentence to rb-tts-0 (not playing)
        let ttsReady = false;
        for (let i = 0; i < 8 && !ttsReady; i++) {
            ttsReady = await safe(() => {
                if (!RB.EPUBReader.epubPlayer) return false;
                if (!RB.EPUBReader.epubPlayer.isCurrentAssetTTS()) return false;
                RB.EPUBReader.epubPlayer.playFromMOFragment('rb-tts-0', false);
                const loc = RB.EPUBReader.epubPlayer.getPlaybackLocation();
                return !!(loc && loc.mode === 'tts' && loc.id === 'rb-tts-0' && loc.text);
            });
            if (!ttsReady) {
                await safe(() => { RB.EPUBReader.goToNextChapter(); });
                await new Promise((r) => setTimeout(r, 2500));
            }
        }
        check('producer playback location available (tts)', ttsReady);
        if (ttsReady) {
            const prodMark = await safe(() => {
                const before = RB.Producer.countMarks(RB.EPUBReader.itemID);
                const loc    = RB.EPUBReader.epubPlayer.getPlaybackLocation();
                RB.EPUBReader.onProducerMark();
                const marks = RB.Producer.getMarks(RB.EPUBReader.itemID);
                const m     = marks[marks.length - 1];
                return {
                    before: before,
                    after: marks.length,
                    mode: m.mode,
                    elementId: m.elementId,
                    seq: m.seq,
                    text: m.text,
                    textMatches: m.text === loc.text,
                    href: m.chapter.href,
                    currentHref: RB.EPUBReader.epubPlayer.getCurrentAssetHref(),
                    label: m.chapter.label,
                    hasChapterIndex: typeof m.chapter.index === 'number',
                    badge: (document.getElementById('txtProducerLogCount') || {}).textContent || '',
                };
            });
            check('producer mark records current sentence', prodMark.after === prodMark.before + 1 && prodMark.mode === 'tts' && prodMark.elementId === 'rb-tts-0' && prodMark.textMatches && prodMark.seq === 0, prodMark.text.substring(0, 20));
            check('producer mark stores chapter info', prodMark.href === prodMark.currentHref && prodMark.hasChapterIndex && !!prodMark.label, prodMark.label);
            check('producer mark updates badge', prodMark.badge === '1', prodMark.badge);

            // log popup
            await safe(() => { RB.EPUBReader.openProducerLog(); });
            await new Promise((r) => setTimeout(r, 600));
            const prodLog = await safe(() => {
                const popup = document.getElementById('divPopupProducerLog');
                const html  = (document.getElementById('lstProducerLog') || {}).innerHTML || '';
                const marks = RB.Producer.getMarks(RB.EPUBReader.itemID);
                const snippet = (marks.length > 0) ? RB.Producer.escapeHTML(marks[0].text.substring(0, 8)) : '';
                const res = {
                    visible: popup ? getComputedStyle(popup).display !== 'none' : false,
                    rows: document.querySelectorAll('#lstProducerLog li').length,
                    hasText: (snippet.length > 0) && (html.indexOf(snippet) >= 0),
                };
                RB.UI.closeDialog();
                return res;
            });
            await new Promise((r) => setTimeout(r, 300));
            check('producer log popup lists marks', prodLog.visible && prodLog.rows >= 2 && prodLog.hasText, JSON.stringify(prodLog));

            // playback speed button
            const prodSpeed = await safe(() => {
                RB.EPUBReader.onProducerSpeed(1);
                const faster = RB.EPUBReader.drs.getValue('EPUB_PLAYBACK_SPEED');
                const label  = (document.getElementById('txtProducerSpeed') || {}).textContent || '';
                RB.EPUBReader.onProducerSpeed(-1);
                const back = RB.EPUBReader.drs.getValue('EPUB_PLAYBACK_SPEED');
                return { faster: faster, label: label, back: back };
            });
            check('producer speed button cycles speed', prodSpeed.faster === '1.1' && prodSpeed.label === '1.1×' && prodSpeed.back === '1.0', JSON.stringify(prodSpeed));

            // replay the current sentence
            const prodRepeat = await safe(() => {
                const ok = RB.EPUBReader.epubPlayer.repeatCurrent();
                const state = RB.EPUBReader.epubPlayer.getMOState();
                RB.EPUBReader.epubPlayer.stop();
                return { ok: ok, state: state };
            });
            check('producer repeat replays current sentence', prodRepeat.ok === true, JSON.stringify(prodRepeat));

            // jump to the mark (same sentence: replay)
            const prodJump = await safe(() => {
                RB.EPUBReader.epubPlayer.playFromMOFragment('rb-tts-0', false);
                const marks = RB.Producer.getMarks(RB.EPUBReader.itemID);
                RB.EPUBReader.jumpToProducerMark(marks[marks.length - 1].id);
                const id = RB.EPUBReader.epubPlayer.getCurrentMOID();
                RB.EPUBReader.epubPlayer.stop();
                return { id: id };
            });
            check('producer jump keeps the marked sentence', prodJump.id === 'rb-tts-0', JSON.stringify(prodJump));
        }

        // export / save / delete in settings
        await page.goto(BASE + '/settings.html', { waitUntil: 'networkidle2' });
        await new Promise((r) => setTimeout(r, 2500));
        const prodExport = await safe(() => {
            RB.Settings.refreshProducerLogSummary();
            const summary = (document.getElementById('txtProducerLogSummary') || {}).textContent || '';
            const csv  = RB.Producer.buildExport('csv');
            const json = RB.Producer.buildExport('json');
            let jsonOk = false;
            if (json) {
                try {
                    const o = JSON.parse(json.text);
                    jsonOk = (o.version === 1) && Array.isArray(o.books) && (o.books.length >= 1) && (o.books[0].marks.length >= 1);
                } catch (e) { jsonOk = false; }
            }
            return {
                summary: summary,
                csvMime: csv ? csv.mime : null,
                csvBom: csv ? (csv.text.charCodeAt(0) === 0xFEFF) : false,
                csvHeader: csv ? csv.text.split('\r\n')[0] : '',
                csvHasMark: csv ? (csv.text.indexOf('rb-tts-0') >= 0) : false,
                jsonMime: json ? json.mime : null,
                jsonOk: jsonOk,
            };
        });
        check('producer summary counts marks', /1/.test(prodExport.summary), prodExport.summary);
        check('producer CSV export', prodExport.csvBom && prodExport.csvMime === 'text/csv' && /book_title/.test(prodExport.csvHeader) && prodExport.csvHasMark, prodExport.csvHeader);
        check('producer JSON export', prodExport.jsonOk && prodExport.jsonMime === 'application/json', prodExport.jsonMime);

        const prodSave = await safe(() => new Promise((resolve) => {
            const orig = RB.Producer.buildExport;
            const exp  = orig('csv');
            RB.Producer.buildExport = function() {
                return { filename: 'rb-producer-test.csv', mime: 'text/csv', text: exp.text, marks: 1, books: 1 };
            };
            RB.Producer.save();
            RB.Producer.buildExport = orig;
            let tries = 0;
            const poll = function() {
                Commander.createEvent('checkFileExists', JSON.stringify({ path: 'data/exports/rb-producer-test.csv' }), function(exists) {
                    tries++;
                    if (exists === 'fileexists') {
                        Commander.createEvent('deleteRelative', JSON.stringify({ path: 'exports/rb-producer-test.csv' }), function() {
                            resolve({ exists: exists });
                        }, function() {
                            resolve({ exists: exists });
                        });
                    } else if (tries < 20) {
                        setTimeout(poll, 100);
                    } else {
                        resolve({ exists: exists });
                    }
                }, function() {
                    resolve({ exists: 'err' });
                });
            };
            setTimeout(poll, 200);
        }));
        check('producer save writes file under exports', prodSave.exists === 'fileexists', prodSave.exists);

        const prodDelete = await safe(() => {
            const b = document.getElementById('btnProducerLogDelete');
            b.click();
            const confirmText = (document.getElementById('txtProducerLogDelete') || {}).textContent || '';
            const stillThere  = RB.Producer.countAll().marks;
            b.click();
            return {
                confirmText: confirmText,
                stillThere: stillThere,
                after: RB.Producer.countAll().marks,
            };
        });
        check('producer delete asks confirmation then clears all marks', prodDelete.stillThere >= 1 && prodDelete.after === 0 && prodDelete.confirmText.length > 0, JSON.stringify(prodDelete));

        // ---- old kana usage conversion for TTS (kyukana) ---------------
        console.log('[kyukana]');
        await openBook('旧かな文テスト');
        let kyukanaStyle = null;
        for (let i = 0; i < 15 && !kyukanaStyle; i++) {
            kyukanaStyle = await safe(() => (RB.EPUBReader.epubPlayer) ? RB.EPUBReader.epubPlayer.getKyukanaStyle() : null);
            if (!kyukanaStyle) { await new Promise((r) => setTimeout(r, 500)); }
        }
        check('kyukana detects old kana usage on open', kyukanaStyle === 'KYUKANA', '' + kyukanaStyle);
        let kyukanaLoc = null;
        for (let i = 0; i < 20; i++) {
            kyukanaLoc = await safe(() => {
                const p = RB.EPUBReader.epubPlayer;
                if (!p || !p.isCurrentAssetTTS()) { return null; }
                p.playFromMOFragment('rb-tts-0', false);
                return p.getPlaybackLocation();
            });
            if (kyukanaLoc && kyukanaLoc.text) { break; }
            await new Promise((r) => setTimeout(r, 500));
        }
        check('kyukana converts the spoken TTS text', kyukanaLoc && kyukanaLoc.text === '私はそう思いますが、彼は違うと言っていました。', kyukanaLoc ? kyukanaLoc.text : 'null');
        check('kyukana keeps the displayed text in sourceText', kyukanaLoc && kyukanaLoc.sourceText === '私はさう思ひますが、彼は違ふと言つてゐました。', kyukanaLoc ? kyukanaLoc.sourceText : 'null');
        const kyukanaSpeak = await safe(() => {
            const orig = RB.EPUBReader.BrowserTts.speak;
            let captured = null;
            RB.EPUBReader.BrowserTts.speak = function(o) {
                if (o && o.utterances && o.utterances.length > 0) { captured = o.utterances[0].text; }
                return Promise.resolve({});
            };
            const ok = RB.EPUBReader.epubPlayer.repeatCurrent();
            RB.EPUBReader.epubPlayer.stop();
            RB.EPUBReader.BrowserTts.speak = orig;
            return { ok: ok, captured: captured };
        });
        check('kyukana sends converted text to the TTS engine', kyukanaSpeak.captured === '私はそう思いますが、彼は違うと言っていました。', kyukanaSpeak.captured);
        await page.screenshot({ path: SHOTS + '/07-kyukana.png' });

        // setting off: no detection, no conversion
        await safe(() => { localStorage.setItem('app_reader_tts_kyukana_key', 'false'); });
        await openBook('旧かな文テスト');
        let kyukanaOff = null;
        for (let i = 0; i < 20; i++) {
            kyukanaOff = await safe(() => {
                const p = RB.EPUBReader.epubPlayer;
                if (!p || !p.isCurrentAssetTTS()) { return null; }
                p.playFromMOFragment('rb-tts-0', false);
                const loc = p.getPlaybackLocation();
                return { style: p.getKyukanaStyle(), text: loc ? loc.text : null };
            });
            if (kyukanaOff && kyukanaOff.text) { break; }
            await new Promise((r) => setTimeout(r, 500));
        }
        check('kyukana setting off skips detection and conversion', kyukanaOff && kyukanaOff.style === null && kyukanaOff.text === '私はさう思ひますが、彼は違ふと言つてゐました。', JSON.stringify(kyukanaOff));
        await safe(() => { localStorage.setItem('app_reader_tts_kyukana_key', 'true'); });

        // ---- cbz ------------------------------------------------------
        console.log('[cbz reader]');
        await openBook('Sample Comic');
        const cbz = await safe(() => {
            const img = document.querySelector('#divPanzoomInner img');
            return { found: !!img, w: img ? img.naturalWidth : 0 };
        });
        check('cbz image loads', cbz.found && cbz.w > 0, 'w=' + cbz.w);
        await page.screenshot({ path: SHOTS + '/04-cbz.png' });

        // ---- abz ------------------------------------------------------
        console.log('[abz reader]');
        await openBook('Sample Audiobook');
        const abz = await safe(() => document.querySelectorAll('#lstTracks li').length);
        check('abz tracks listed', abz >= 2, abz + ' tracks');
        await page.screenshot({ path: SHOTS + '/05-abz.png' });

        // ---- color picker (spectrum) ----------------------------------
        console.log('[color picker]');
        await page.goto(BASE + '/epub.settings.html', { waitUntil: 'networkidle2' });
        await new Promise((r) => setTimeout(r, 2500));
        const kyukanaSetting = await safe(() => {
            const cb = document.getElementById('inpchkToggleKyukana');
            return { exists: !!cb, checked: cb ? cb.checked : null };
        });
        check('epub settings has kyukana toggle on by default', kyukanaSetting.exists && kyukanaSetting.checked === true, JSON.stringify(kyukanaSetting));
        await safe(() => { const b = document.getElementById('optPreferencesDialogBackColor'); if (b) b.click(); });
        await new Promise((r) => setTimeout(r, 400));
        const spectrum = await safe(() => ({
            open: !!document.querySelector('.rb-spectrum-swatch'),
            swatches: document.querySelectorAll('.rb-spectrum-swatch').length,
            hasOk: !!document.getElementById('rb-spectrum-ok'),
        }));
        check('color picker opens', spectrum.open && spectrum.swatches > 0, spectrum.swatches + ' swatches');
        check('color picker OK button', spectrum.hasOk);
        if (spectrum.open) {
            await safe(() => { const sw = document.querySelector('.rb-spectrum-swatch[data-c="#ff0000"]'); if (sw) sw.click(); });
            await safe(() => { const ok = document.getElementById('rb-spectrum-ok'); if (ok) ok.click(); });
            await new Promise((r) => setTimeout(r, 300));
            const closed = await safe(() => { const v = document.getElementById('rb-spectrum-value'); return v ? getComputedStyle(v.parentElement.parentElement).display : null; });
            check('color picker closes after OK', closed === 'none', closed);
        }
        await page.screenshot({ path: SHOTS + '/06-settings.png' });

    } catch (e) {
        console.error('FATAL: ' + e);
        failCount++;
        failures.push('fatal: ' + e.message);
    }

    const consoleErrorsFiltered = consoleErrors.filter((e) => e.indexOf('encryption.xml') === -1);
    check('no console/page errors', consoleErrorsFiltered.length === 0, consoleErrorsFiltered.length + ' error(s)');
    if (consoleErrorsFiltered.length) {
        console.log('Console errors:');
        consoleErrorsFiltered.slice(0, 15).forEach((e) => console.log('  - ' + e.substring(0, 200)));
    }
    const unique404 = Array.from(new Set(notFound));
    if (unique404.length) {
        console.log('HTTP 4xx:');
        unique404.slice(0, 15).forEach((u) => console.log('  - ' + u));
    }

    console.log('');
    console.log('==========================================');
    console.log('Result: ' + passCount + ' passed, ' + failCount + ' failed');
    if (failures.length) {
        console.log('Failed: ' + failures.join(', '));
    }
    console.log('Screenshots: ' + SHOTS);

    await browser.close().catch(() => {});
    process.exit(failCount ? 1 : 0);
}

main().catch((e) => { console.error(e); process.exit(1); });