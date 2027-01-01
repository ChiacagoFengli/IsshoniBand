// Run with Node, Playwright and its Chromium. GP_BROWSER_CHANNEL=msedge also works.
// No network access, user files or songs are needed. Every test builds its own exercise.
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const root = path.join(__dirname, '../app/src/main/assets/gp');
const tab = require(path.join(root, 'alphaTab.min.js'));
const origin = 'https://appassets.androidplatform.net/gp/';
const mime = {
    'index.html':'text/html', 'reader.js':'application/javascript', 'flow.js':'application/javascript',
    'alphaTab.min.js':'application/javascript', 'parse.js':'application/javascript',
    'Bravura.woff2':'font/woff2', source:'application/octet-stream'
};

function exercise(change = () => {}) {
    const settings = new tab.Settings();
    const input = new tab.importer.AlphaTexImporter();
    const bars = Array(24).fill('0.6.4 0.6.4 0.6.4 0.6.4');
    bars.fill('r.1', 7, 11);
    input.initFromString('\\title "拍位练习" \\track "吉他" \\capo 2 \\tempo 120 ' +
        bars.join(' | ') + ' \\track "贝斯" \\instrument 33 ' + Array(24).fill('r.1').join(' | '), settings);
    const score = input.readScore();
    score.masterBars[0].isRepeatStart = true;
    score.stylesheet.perTrackMultiBarRest = new Set([0]);
    score.masterBars[3].repeatCount = 2;
    change(score);
    return Buffer.from(new tab.exporter.Gp7Exporter().export(score, settings));
}

function changingMeter() {
    const settings = new tab.Settings();
    const input = new tab.importer.AlphaTexImporter();
    input.initFromString('\\title "变拍练习" \\track "拍位" \\tempo 120 ' +
        '\\ts 4 4 0.6.8 | \\ts 3 4 0.6.4 0.6.4 0.6.4 | \\ts 6 8 ' +
        Array(6).fill('0.6.8').join(' ') + ' | \\ts 7 8 r.2 r.4 r.8 | \\ts 4 4 0.6.4 | r.1', settings);
    const score = input.readScore();
    score.masterBars[0].isAnacrusis = true;
    score.masterBars[1].isRepeatStart = true;
    score.masterBars[2].repeatCount = 2;
    return Buffer.from(new tab.exporter.Gp7Exporter().export(score, settings));
}

async function open(browser, file, test) {
    const errors = [];
    const page = await browser.newPage({
        viewport:{width:410, height:614}, hasTouch:true, isMobile:true, locale:'zh-CN'
    });
    page.on('pageerror', e => errors.push(String(e)));
    await page.route('**/*', route => {
        const url = route.request().url();
        const name = url.slice(origin.length);
        if (!url.startsWith(origin) || !Object.hasOwn(mime, name)) {
            errors.push('Unexpected resource ' + url);
            return route.abort();
        }
        return route.fulfill({status:200, contentType:mime[name],
            body:name === 'source' ? file : fs.readFileSync(path.join(root, name))});
    });
    await page.addInitScript(() => {
        window.audioStarts = 0;
        for (const name of ['AudioContext', 'webkitAudioContext']) {
            const Audio = window[name];
            if (Audio) window[name] = class extends Audio {
                constructor(...args) { super(...args); window.audioStarts++; }
            };
        }
    });
    await page.goto(origin + 'index.html');
    await page.evaluate(() => {
        const channel = new MessageChannel();
        window.events = [];
        window.send = data => channel.port1.postMessage(JSON.stringify(data));
        channel.port1.onmessage = e => {
            const message = JSON.parse(e.data);
            events.push(message);
            if (message.type === 'hello') send({type:'load', track:0, profile:0, zoom:90});
        };
        window.postMessage('gp-start', location.origin, [channel.port2]);
    });
    await page.waitForFunction(() => events.some(e => ['error','ready'].includes(e.type)), null, {timeout:25000});
    const [score, failed] = await page.evaluate(() =>
        ['score', 'error'].map(type => events.find(e => e.type === type)));
    await test(page, score, failed);
    assert.equal(await page.evaluate(() => audioStarts + document.querySelectorAll('audio, video').length), 0);
    assert.deepEqual(errors, []);
    await page.close();
}

async function frame(page, bar, beat = 0) {
    await page.evaluate(data => send(data), {type:'frame', bar, beat, follow:true, resume:true});
    const line = page.locator('#line');
    await line.waitFor({state:bar < 0 ? 'hidden' : 'visible', timeout:3000});
    if (bar < 0) return;
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
    const [highlight, marker] = await Promise.all([page.locator('#area').boundingBox(), line.boundingBox()]);
    assert(highlight && marker && marker.x > highlight.x - 3 && marker.x < highlight.x + highlight.width);
    assert(marker.y + marker.height > 0 && marker.y < page.viewportSize().height);
    return marker;
}

async function checkReader(page, score, failed) {
    assert(!failed, failed?.message);
    assert.equal(score.bpm, 120);
    assert.equal(score.bars.length, 24);
    assert.deepEqual(score.bars[0], [4,4,1,0,0]);
    assert.deepEqual(score.bars[3], [4,4,0,2,0]);
    assert(score.bars.every(b => b[4] === 0));
    assert.equal(score.tempoChange, false);
    assert.equal(score.tracks[0].name,'吉他');
    assert.equal(score.tracks[0].tuning, 'E2 A2 D3 G3 B3 E4');
    assert.match(score.tracks[0].detail,/变调夹 2 品/);
    assert(!score.tracks[0].active.includes(7));
    assert.deepEqual(score.tracks[1].active, []);
    const first = await frame(page, 1, 2);
    await frame(page, -1);
    const after = await frame(page, 1, 2);
    assert(Math.abs(first.x - after.x) < 1);
    await page.touchscreen.tap(after.x + 1, after.y + after.height * .4);
    await page.waitForFunction(() => events.some(e => e.type === 'tap'));
    const tap = await page.evaluate(() => events.find(e => e.type === 'tap'));
    assert.equal(tap.bar, 1);
    assert.equal(tap.beat, 2);
    await frame(page, 7);
    await frame(page, 8, 3);
    await frame(page, 10, 1);
    await frame(page, 20);
    assert(await page.evaluate(() => scrollY > 0));
    await frame(page, 0);
    await page.setViewportSize({width:720, height:360});
    await page.waitForFunction(() => events.filter(e => e.type === 'ready').length > 1);
    await frame(page, 19, 2);
    for (const [track, profile, zoom] of [[1,0,110], [0,1,55], [0,2,180]]) {
        const count = await page.evaluate(() => events.filter(e => e.type === 'ready').length);
        await page.evaluate(data => send(data), {type:'render', track, profile, zoom});
        await page.waitForFunction(({count, track}) => {
            const ready = events.filter(e => e.type === 'ready');
            return ready.length > count && ready.at(-1).track === track;
        }, {count, track}, {timeout:5000});
        await frame(page, 6, 1);
    }
    assert(!await page.evaluate(() => events.some(e => ['noBounds','error'].includes(e.type))));
}

// Guard both sides of a loop cut. Rounding the destination back into
// the previous measure used to silently consume the entire slice budget.
function checkSlices() {
    const {Path} = new Function(fs.readFileSync(path.join(root,'flow.js'),'utf8')+'\nreturn GpFlow;')();
    const boxes = [203.75,118,202.8,190,92,157,70.4].map((w,i)=>({visualBounds:{x:20+i*260,w}}));
    const order = [0,1,2,3,1,2,3,4,5,6];
    const path0 = new Path({ticks:boxes.map(()=>3840)},order,boxes,({visualBounds:r})=>
        [[0,r.x+30],[1,r.x+r.w*.46],[2,r.x+r.w*.63],[4,r.x+r.w]]);
    assert.equal(path0.visit(1,4),4);
    assert.equal(path0.visit(1,-1),1);
    for (let i=0; i<1600; i++) {
        const a = (i%123)/4, b = a + 1 + (i%31)/4;
        const cycle = path0.cycle({loop:[a,b,a],wrapped:!!(i%2)});
        const t = a+(b-a)*(i%51)/51;
        const width = 560+i%384;
        const left = Math.max(cycle.wrapped?-width:-20,path0.camera(t)-width*.3);
        const spans = path0.slices(left,left+width,cycle);
        assert(spans.every(s=>s.w>0 && s.src+s.w<=cycle.b+.0001));
        assert(spans.some(s=>s.v===Math.floor(t/4) && Math.abs(s.dest-s.src)<.001));
        assert(Math.abs(spans.reduce((sum,s)=>sum+s.w,0)-width)<.01);
    }
}

async function checkRibbon(page, score, failed) {
    assert(!failed, failed?.message);
    const order = score.bars.map((_,i)=>i);
    const endings = score.bars[3][4] === 7;
    if (endings) order.splice(4,0,0,1,2);
    else order.splice(4,0,0,1,2,3);
    const sendToPage = msg=>page.evaluate(data=>send(data),msg);
    const readyCount = ()=>page.evaluate(()=>events.filter(e=>e.type==='ready').length);
    async function reflow(action,layout) {
        const count = await readyCount();
        await action();
        await page.waitForFunction(({count,layout})=>{
            const list = events.filter(e=>e.type==='ready');
            return list.length>count && list.at(-1).layout===layout;
        },{count,layout},{timeout:6000});
    }
    await sendToPage({type:'course',order,manual:false});
    await reflow(()=>page.setViewportSize({width:780,height:276}),'HORIZONTAL');
    // Verify the clipping parent, too. A correctly painted canvas
    // can be invisible inside a zero-height Android WebView container.
    assert.equal(await page.evaluate(()=>document.getElementById('page').clientHeight),276);
    assert.equal(await page.evaluate(()=>document.documentElement.style.getPropertyValue('--view-height')),'276px');
    const at = async (visit,beat=0,changes={})=>{
        await sendToPage({type:'frame',bar:order[visit]??-1,visit,beat,follow:true,resume:true,...changes});
        await page.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done()))));
        return page.locator('#line').boundingBox();
    };
    const tap = async (x,y)=>{
        const n = await page.evaluate(()=>events.filter(e=>e.type==='tap').length);
        await page.touchscreen.tap(x,y);
        await page.waitForFunction(n=>events.filter(e=>e.type==='tap').length>n,n,{timeout:3000});
        return page.evaluate(()=>events.filter(e=>e.type==='tap').at(-1));
    };
    const line = await at(3,3.35);
    const current = await page.locator('#area').boundingBox();
    const next = await tap(current.x+current.width+24,line.y+line.height/2);
    assert.deepEqual([next.bar,next.visit],[0,4]);
    const repeated = await at(4,1);
    const selected = await tap(repeated.x+1,repeated.y+repeated.height/2);
    assert.deepEqual([selected.bar,selected.visit,selected.beat],[0,4,1]);
    if (endings) {
        const tail = await at(6,3.35);
        const active = await page.locator('#area').boundingBox();
        const second = await tap(active.x+active.width+24,tail.y+tail.height/2);
        assert.deepEqual([second.bar,second.visit],[4,7]);
        return;
    }
    const last = await at(8,2.5,{loop:[28,36,32],wrapped:true});
    const ahead = await page.locator('#area').boundingBox();
    assert.equal((await tap(ahead.x+ahead.width+24,last.y+last.height/2)).visit,7);
    await at(20);
    assert.equal(await at(-1,0,{waiting:true}),null);
    assert.equal((await tap(55,138)).visit,0);
    const paused = await at(10,2);
    await sendToPage({type:'pan',x:150,y:0});
    await page.waitForFunction(()=>events.some(e=>e.type==='browse'));
    const moved = await at(10,2,{resume:false,follow:false});
    assert(moved && moved.x<paused.x-50);
    assert(Math.abs((await at(10,2)).x-paused.x)<1);
    await reflow(()=>sendToPage({type:'render',zoom:145,profile:2,layout:'HORIZONTAL'}),'HORIZONTAL');
    const large = await page.locator('#line').boundingBox();
    assert(large.y>=0 && large.y+large.height<=277);
    await reflow(()=>sendToPage({type:'render',zoom:95,profile:0,layout:'PAGE'}),'PAGE');
    await page.waitForTimeout(500); // no player-initiated scroll back to the start
    const held = await page.locator('#line').boundingBox();
    assert(held.y+held.height>0 && held.y<276);
    assert(!await page.evaluate(()=>events.some(e=>['noBounds','error'].includes(e.type))));
}

// A bend in a later bar is measured before the first tile is painted.
// Exercise this on a fresh reader, including a file that hides TAB initially.
async function checkBend(browser, showTab) {
    const file = exercise(s => {
        const staff = s.tracks[0].staves[0];
        staff.showStandardNotation = !showTab;
        staff.showTablature = showTab;
        const note = staff.bars[18].voices[0].beats[0].notes[0];
        note.addBendPoint(new tab.model.BendPoint(0, 0));
        note.addBendPoint(new tab.model.BendPoint(tab.model.BendPoint.MaxPosition, 4));
    });
    const parsed = tab.importer.ScoreLoader.loadScoreFromBytes(file, new tab.Settings());
    const staff = parsed.tracks[0].staves[0];
    assert.equal(staff.showTablature, showTab);
    assert(staff.bars[18].voices[0].beats[0].notes[0].hasBend);
    await open(browser, file, async (page, score, failed) => {
        assert(!failed, failed?.message);
        assert(score.tracks[0].canTab);
        await frame(page, 18);
        for (const [profile, layout] of [[1,'PAGE'], [2,'HORIZONTAL'], [0,'PAGE']]) {
            const start = await page.evaluate(msg => {
                const n = events.length;
                send(msg);
                return n;
            }, {type:'render', track:0, zoom:85, profile, layout});
            await page.waitForFunction(n => events.slice(n).some(e =>
                e.type === 'ready' || e.type === 'error'), start, {timeout:5000});
            const result = await page.evaluate(n => events.slice(n).find(e =>
                e.type === 'ready' || e.type === 'error'), start);
            assert.equal(result.type, 'ready', result.message);
            assert.equal(result.layout, layout);
            await frame(page, 18);
        }
        assert(!await page.evaluate(() => events.some(e => e.type === 'error' || e.type === 'noBounds')));
    });
}

async function main() {
    checkSlices();
    const browser = await chromium.launch({channel:process.env.GP_BROWSER_CHANNEL, headless:true});
    try {
        await checkBend(browser, true);
        await checkBend(browser, false);
        await open(browser, exercise(), checkReader);
        await open(browser, exercise(), checkRibbon);
        await open(browser, exercise(s => {
            s.masterBars[3].alternateEndings = 1;
            s.masterBars[4].alternateEndings = 2;
        }), async (page, score, failed) => {
            assert(!failed, failed?.message);
            assert.deepEqual(score.bars[3],[4,4,0,2,7]);
            assert.deepEqual(score.bars[4],[4,4,0,0,8]);
            await checkRibbon(page, score, failed);
        });
        await open(browser, exercise(s => {
            s.masterBars[5].tempoAutomations.push(tab.model.Automation.buildTempoAutomation(false, 0, 132, 2));
            s.masterBars[3].alternateEndings = 1;
        }), (_, score) => {
            assert(score.tempoChange);
            assert.equal(score.tempoBar, 6);
            assert.equal(score.bars[3][4], 5);
        });
        await open(browser, exercise(s => {
            s.masterBars[0].isAnacrusis = true;
            s.masterBars[1].timeSignatureNumerator = 3;
        }), (_, score) => {
            assert.equal(score.bars[0][4], 0);
            assert.equal(score.bars[1][0], 3);
            assert.equal(score.bars[1][4], 6); // four written quarters cross a 3/4 bar line
        });
        await open(browser, changingMeter(), async (page, score, failed) => {
            assert(!failed, failed?.message);
            assert.deepEqual(score.ticks, [480, 2880, 2880, 3360, 3840, 3840]);
            assert.deepEqual(score.numbers, ['弱起', '1', '2', '3', '4', '5']);
            assert(score.bars.every(b => b[4] === 0));
            assert(!score.tempoChange);
            assert.equal(score.bars[1][2], 1);
            assert.equal(score.bars[2][3], 2);
            await frame(page, 0, .49);
            for (let n = 0; n < 6; n++) {
                const mark = await frame(page, 2, n * .5);
                await page.touchscreen.tap(mark.x + 1, mark.y + mark.height * .4);
                await page.waitForFunction(i => events.filter(e => e.type === 'tap').length > i, n, {timeout:3000});
                const tap = await page.evaluate(() => events.filter(e => e.type === 'tap').at(-1));
                assert.deepEqual([tap.bar, tap.beat], [2, n]);
            }
            await frame(page, 3, 3.45);
            await frame(page, 4, 3.9); // a sparse bar still spans four beats
            assert(!await page.evaluate(() => events.some(e => ['noBounds','error'].includes(e.type))));
        });
        await open(browser, Buffer.from('PK\u0003\u0004invalid file'), (_, score, failed) => {
            assert(!score && failed?.message);
        });
        console.log('GP reader passed: bends, hidden TAB, bars, mixed meter, pickup, sparse tails, 6/8 taps, repeat, first/second endings, rests, cursor, zoom, rotation, horizontal scroll, loop cuts, repeat taps, waiting, tracks, silent mode, invalid file');
    } finally {
        await browser.close();
    }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
