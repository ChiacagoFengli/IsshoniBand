// Keep the file parser off the WebView UI thread. No player, MIDI synthesis or network inputs.
'use strict';
// The bundled alphaTab library is prepended by the reader before this worker starts.
// Old GP files do not store a code page. Try Chinese and UTF-8 only for
// names which contain adjacent high bytes; leave ordinary Latin text alone.
function legacyNames(score) {
    const table = new TextDecoder('windows-1252').decode(Uint8Array.from({length:256}, (_, i) => i));
    function restore(value) {
        if (!value || !/[^\x00-\x7f]{2}/.test(value)) return value;
        const list = Array.from(value, ch => table.indexOf(ch));
        if (list.includes(-1)) return value;
        for (const label of ['utf-8', 'gb18030']) {
            try {
                const decoded = new TextDecoder(label, {fatal:true}).decode(new Uint8Array(list));
                if (/[\u3400-\u9fff\u3040-\u30ff]/.test(decoded)) return decoded;
            } catch (_) { /* The next encoding may fit. */ }
        }
        return value;
    }
    for (const field of ['title','subTitle','artist','album','music','words','copyright']) {
        if (score[field]) score[field] = restore(score[field]);
    }
    for (const track of score.tracks) {
        track.name = restore(track.name);
        track.shortName = restore(track.shortName);
    }
    for (const bar of score.masterBars) if (bar.section) bar.section.text = restore(bar.section.text);
}
onmessage = function (event) {
    try {
        const options = new alphaTab.Settings();
        options.importer.maxDecodingBufferSize = 24 * 1024 * 1024;
        const bytes = new Uint8Array(event.data);
        const score = alphaTab.importer.ScoreLoader.loadScoreFromBytes(bytes, options);
        const tracks = score.tracks, bars = score.masterBars;
        if (!tracks.length || !bars.length) throw new Error('empty');
        if (bars.length > 2400 || tracks.length > 64 || bars.length * tracks.length > 24000) {
            postMessage({ error:'乐谱过大，请减少声部或分段导出。' }); return;
        }
        if (bytes[1] === 70 && bytes[2] === 73) legacyNames(score);
        // Embedded audio never leaves this worker.
        score.backingTrack = null;
        let units=0;
        const written = new Float64Array(bars.length);
        for (const t of tracks) {
            for (const s of t.staves) for (const bar of s.bars) {
                for (const v of bar.voices) units += v.beats.length;
                written[bar.index] = Math.max(written[bar.index], bar.calculateDuration());
            }
        }
        if (units > 120000) { postMessage({error:'这份谱的内容太多，请分段导出。'}); return; }
        // A sparse voice can end before the bar line. The gap is still time in
        // the score. Only an explicit pickup or a shorter clock span shortens it.
        const ticks = bars.map((bar, i) => {
            const nominal = bar.calculateDuration(false);
            const next = bars[i + 1];
            const span = next ? next.start - bar.start : nominal;
            const duration = bar.isAnacrusis ? bar.calculateDuration() : span;
            if (!Number.isFinite(duration) || duration <= 0) return 0;
            // If a voice spills across the next bar, the order is ambiguous.
            if (written[i] > duration + 2) return -1;
            return Math.round(duration);
        });
        postMessage({ score:alphaTab.model.JsonConverter.scoreToJsObject(score), ticks });
    } catch (_) {
        postMessage({error:'无法读取这份 GP 谱，请检查文件是否完整或换个版本导出。'});
    }
};
