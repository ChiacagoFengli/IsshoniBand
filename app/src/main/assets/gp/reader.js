// One transferred message port, scoped to the private appassets origin. No Java objects exposed.
'use strict';
(function () {
    const el = id => document.getElementById(id);
    const scoreBox = el('score'), area = el('area'), line = el('line');
    let port, api, worker, score, meta, tick, selected = 0, zoom = 100, ready = false;
    let scrollTarget = -1, userDrag = false, timer, dragStart, pinch, targetZoom;
    let pendingReveal = -1, suppressTapUntil = 0;
    let tiles, ribbon, order, boxes = [], cached = new Map();
    let layout = 'AUTO', horizontal = false, manual = false, first = true;
    let resizeTimer, generation = 0, animation = 0, renderAnchor, fingerAnchor;
    let profileMode = 0, tickTime = 0, width = innerWidth, height = innerHeight;
    const lane = el('lane');
    const originalNotation = new WeakMap();
    const send = data => { if (port) port.postMessage(JSON.stringify(data)); };
    function fail(reason) {
        clearTimeout(timer);
        if (worker) { worker.terminate(); worker = null; }
        send({ type:'error', message: reason });
    }
    function summary(doc, ticks) {
        let tempoBar = 0;
        function changedAt(index) {
            if (!tempoBar || index + 1 < tempoBar) tempoBar = index + 1;
        }
        // Preserve the five-integer local chart format. Legacy readers treat
        // unfamiliar nonzero codes as manual-only. Never mask timing issues.
        const hasSecond = doc.masterBars.some(m => m.alternateEndings === 2);
        const bars = doc.masterBars.map((m, i) => {
            if (m.tempoAutomations && m.tempoAutomations.some(a => Math.abs(a.value - doc.tempo) > 0.01)) changedAt(i);
            // Codes 7/8 mark the first/second ending; native readers validate the pair.
            const mask = m.alternateEndings || 0;
            const ending = mask === 1 && hasSecond ? 7 : mask === 2 ? 8 : mask ? 5 : 0;
            const reason = m.isFreeTime ? 2 : m.fermata && m.fermata.size ? 3 :
                m.directions && m.directions.size ? 4 : ticks[i] < 0 ? 6 : ticks[i] > 0 ? ending : 1;
            return [m.timeSignatureNumerator, m.timeSignatureDenominator, m.isRepeatStart ? 1 : 0,
                m.repeatCount || 0, reason];
        });
        const tracks = doc.tracks.map((track, i) => {
            const staff = track.staves[0];
            const used = new Set();
            for (const st of track.staves) for (const bar of st.bars) for (const v of bar.voices) {
                if (v.beats.some(b => b.notes.length > 0 || !b.isRest && !b.isEmpty)) used.add(bar.index);
                for (const b of v.beats) {
                    if (b.automations && b.automations.some(a => a.type === alphaTab.model.AutomationType.Tempo &&
                        Math.abs(a.value - doc.tempo) > 0.01)) changedAt(bar.index);
                }
            }
            const count = staff.tuning ? staff.tuning.length : 0;
            const tab = count > 0 && track.staves.length === 1 && !staff.isPercussion;
            const pitch = ['C','C♯','D','D♯','E','F','F♯','G','G♯','A','A♯','B'];
            const tuning = tab && count <= 12 && Array.from(staff.tuning).every(n => Number.isInteger(n) && n >= 0 && n < 128)
                ? Array.from(staff.tuning).reverse().map(n => pitch[n % 12] + (Math.floor(n / 12) - 1)).join(' ') : '';
            const type = staff.isPercussion ? '打击乐' : track.staves.length > 1 ? '多行谱' :
                count > 0 ? count + ' 弦' : '五线谱';
            return {
                name: (track.name || track.shortName || '声部 ' + (i + 1)).slice(0,80),
                detail: type + (staff.capo > 0 ? ' · 变调夹 ' + staff.capo + ' 品' : ''),
                canTab: tab, tuning,
                active: Array.from(used).sort((a,b) => a-b)
            };
        });
        // alphaTab leaves the pickup unnumbered and starts bar 1 after it.
        // Keep display text separate from the zero-based lookup index.
        const numbers = doc.masterBars.map((m, i) =>
            (m.barNumberText || (m.isAnacrusis ? '弱起' : String(i + 1))).replace(/[\x00-\x1f]/g, '').trim().slice(0,16)
            || String(i + 1));
        return { type:'score', bpm: Number(doc.tempo) || 0, tempoChange:tempoBar > 0, tempoBar, bars, ticks, numbers, tracks };
    }
    function pageScale() {
        return Math.min(1,Math.max(.6,(window.innerHeight-16)/207));
    }
    function boxAt(bar) { return boxes[bar]; }
    function capture(fx = .5, fy = .5) {
        if (!ready || !boxes.length || tick?.follow && !userDrag) return null;
        const x = width * fx, y = height * fy;
        if (ribbon) {
            const h = ribbon.hit(x);
            if (!h) return null;
            return {bar:h.bar, visit:h.visit, beat:GpFlow.interpolate(anchors(boxAt(h.bar)),h.x,1),fx,fy};
        }
        const px = scrollX + x, py = scrollY + y;
        let target, min = Infinity;
        for (const b of boxes) {
            if (!b) continue;
            const r = b.visualBounds;
            const dx = Math.max(0, r.x - px, px - r.x - r.w);
            const dy = Math.max(0, r.y - py, py - r.y - r.h);
            if (dx*dx + dy*dy < min) { target = b; min = dx*dx + dy*dy; }
        }
        if (!target) return null;
        const r = target.visualBounds;
        return {bar:target.index, beat:GpFlow.interpolate(anchors(target),px,1), fx,fy,
            level:Math.max(0,Math.min(1,(py-r.y)/r.h))};
    }
    function restore(a) {
        const b = a && boxAt(a.bar);
        if (!b) return;
        if (ribbon) ribbon.place(a.bar,a.visit,a.beat,a.fx);
        else {
            const r = b.visualBounds;
            window.scrollTo(Math.max(0,xAt(b,a.beat)-innerWidth*a.fx),
                Math.max(0,r.y+r.h*(a.level ?? .5)-innerHeight*a.fy));
        }
    }
    window.addEventListener('resize', () => {
        clearTimeout(resizeTimer);
        if (!score || !api) return;
        if (!renderAnchor) renderAnchor = capture();
        resizeTimer = setTimeout(() => {
            if (width !== innerWidth || height !== innerHeight) render(selected,zoom,profileMode,layout);
        },125);
    });
    function render(choice,size,profile,mode,fx,fy) {
        if (!renderAnchor) renderAnchor = fingerAnchor || capture(fx,fy);
        fingerAnchor = null;
        profileMode = profile || 0;
        selected = Math.min(Math.max(choice || 0,0),score.tracks.length-1);
        zoom = Math.min(180,Math.max(55,size || 85));
        layout = mode || layout;
        width = innerWidth;
        height = innerHeight;
        // Some Android WebViews resolve 100vh to zero during a full-screen
        // transition. Use the same measured height as the canvas and cursor.
        document.documentElement.style.setProperty('--view-height',height + 'px');
        scoreBox.style.width = width + 'px';
        // Measure complete systems in page mode for AUTO. The transport's
        // temporary overlay never changes the dimensions of this viewport.
        typeset(layout === 'HORIZONTAL');
    }
    function typeset(asRibbon) {
        ++generation;
        ready = false;
        cancelAnimationFrame(animation);
        area.style.display = line.style.display = 'none';
        scrollTarget = -1;
        horizontal = asRibbon;
        ribbon = null;
        document.body.classList.toggle('ribbon',asRibbon);
        if (asRibbon) window.scrollTo(0,0);
        else { lane.width = 1; lane.height = 1; }
        tiles.reset(asRibbon);
        const track = meta.tracks[selected];
        const display = api.settings.display;
        // In the ribbon the same printed number can occur multiple times.
        // Draw it once per visit with the pass / loop cue in the top margin.
        const elements = api.settings.notation.elements;
        if (asRibbon) elements.set(alphaTab.NotationElement.BarNumber,false);
        else elements.delete(alphaTab.NotationElement.BarNumber);
        // A tempo printed above a pickup may extend into the next
        // measure. Keep a constant tempo with the first visit's label so
        // the end of the number doesn't reappear on a later repeat.
        if (asRibbon && !meta.tempoChange && meta.bpm > 0 && height > 138)
            elements.set(alphaTab.NotationElement.EffectTempo,false);
        else elements.delete(alphaTab.NotationElement.EffectTempo);
        display.layoutMode = asRibbon ? alphaTab.LayoutMode.Horizontal : alphaTab.LayoutMode.Page;
        display.scale = zoom / 100 * pageScale();
        display.barCountPerPartial = asRibbon ? 2 : 4;
        // A saved tab/dual view must work even if the file initially hides
        // that staff. The alphaTab profile alone only filters visible staves.
        if (track.canTab) {
            const staff = score.tracks[selected].staves[0];
            if (!originalNotation.has(staff)) originalNotation.set(staff, {
                tab:staff.showTablature, standard:staff.showStandardNotation
            });
            const original = originalNotation.get(staff);
            staff.showTablature = profileMode === 1 || profileMode === 2 || original.tab;
            staff.showStandardNotation = profileMode === 2 || (profileMode !== 1 && original.standard);
        }
        display.staveProfile = track.canTab && profileMode === 1 ? alphaTab.StaveProfile.Tab
            : track.canTab && profileMode === 2 ? alphaTab.StaveProfile.ScoreTab : alphaTab.StaveProfile.Default;
        api.updateSettings();
        api.renderScore(score,[selected]);
    }
    function singleRow() {
        const heights = [];
        let prev;
        for (const b of boxes) {
            if (!b) continue;
            const r = b.visualBounds;
            if (!prev || r.y > prev.y + 2) {
                if (prev) heights.push(r.y + r.h - prev.y);
                prev = r;
            }
        }
        // A short chart that already fits is better left alone.
        if (!heights.length) return boxes.some(b=>b && b.visualBounds.x+b.visualBounds.w>width+2);
        // A phone may just fit two ordinary rows, but cut off the next
        // staff at the top of the song. Allow for clefs, labels and title
        // space without letting a large title force a tablet into one row.
        const opening = heights[0] + Math.min(height * .2,boxes[0].visualBounds.y);
        heights.sort((a,b)=>a-b);
        return Math.max(opening,heights[Math.floor(heights.length / 2)]) + 12 > height;
    }
    function mountRibbon() {
        if (!tiles.height || boxes.some((b,i)=>!b || !tiles.bars[i] || !(b.visualBounds.w>0))) return false;
        ribbon = new GpFlow.Ribbon(lane,tiles,meta,order,boxes,anchors);
        return true;
    }
    function fallback() {
        if (horizontal) {
            layout = 'PAGE';
            typeset(false);
        } else fail('无法绘制这份谱，请重试或换一份文件。');
    }
    function finish() {
        const stamp = generation;
        requestAnimationFrame(() => {
            if (stamp !== generation) return;
            try {
                boxes = meta.bars.map((_,i)=>api.boundsLookup?.findMasterBarByIndex(i));
                cached = new Map();
                if (!boxes[0]) return fallback();
                if (!horizontal && !manual && layout === 'AUTO' && singleRow()) return typeset(true);
                if (horizontal && !mountRibbon()) return fallback();
                if (first) { first = false; send(meta); }
                ready = true;
                clearTimeout(timer);
                const a = renderAnchor;
                renderAnchor = null;
                const waitingReveal = pendingReveal;
                const settle = () => {
                    if (stamp !== generation || !ready) return;
                    if (waitingReveal >= 0) reveal(waitingReveal);
                    else if (a && (!tick?.follow || userDrag)) restore(a);
                    scrollTarget = -1;
                    paint();
                };
                settle();
                // A WebView may commit its new scroll range one frame after
                // renderFinished. Restore the musical anchor after that commit.
                requestAnimationFrame(() => {
                    if (stamp !== generation || !ready) return;
                    settle();
                    send({type:'ready',track:selected,layout:ribbon?'HORIZONTAL':'PAGE'});
                });
            } catch (_) { fallback(); }
        });
    }
    function loaded(result, initial, ticks) {
        try {
            const settings = new alphaTab.Settings();
            settings.core.engine = 'html5';
            settings.core.useWorkers = false;
            settings.core.enableLazyLoading = true;
            settings.core.smuflFontSources = new Map([[alphaTab.FontFileFormat.Woff2, new URL('Bravura.woff2', location.href).href]]);
            settings.player.playerMode = alphaTab.PlayerMode.Disabled;
            settings.player.enableUserInteraction = false;
            // Even a disabled player may scroll to bar 1 after reflow.
            // Keep scroll ownership with the transport / user's gesture.
            settings.player.scrollMode = alphaTab.ScrollMode.Off;
            settings.display.padding = [14,16,14,30];
            settings.display.barCountPerPartial = 4;
            settings.display.firstSystemPaddingTop = 12;
            settings.display.systemPaddingTop = 12;
            settings.display.systemPaddingBottom = 14;
            score = alphaTab.model.JsonConverter.jsObjectToScore(result, settings);
            // Every printed bar needs its own hit area, including consecutive rests.
            if (score.stylesheet) score.stylesheet.perTrackMultiBarRest = null;
            meta = summary(score, ticks);
            api = new alphaTab.AlphaTabApi(scoreBox,settings);
            order = meta.bars.map((_,i)=>i);
            // alphaTab 1.9 measures TAB bends during layout, before the HTML5
            // engine has drawn its first tile. Initialize its text baseline on
            // a detached 1px canvas once, after the engine receives settings.
            let primedCanvas;
            api.renderer.preRender.on(() => {
                const canvas = api.renderer.instance?.canvas;
                if (!canvas || canvas === primedCanvas) return;
                canvas.beginRender(1, 1);
                canvas.endRender();
                primedCanvas = canvas;
            });
            tiles = new GpFlow.Tiles(api);
            api.error.on(fallback);
            api.renderFinished.on(finish);
            render(initial.track,initial.zoom,initial.profile,initial.layout);
        } catch (_) { fail('无法绘制乐谱，请检查文件或更新 Android 系统 WebView。'); }
    }
    async function resource(name) {
        const response = await fetch(name);
        if (!response.ok) throw new Error();
        return response.arrayBuffer();
    }
    async function load(initial) {
        if (!window.alphaTab) { fail('请更新 Android 系统 WebView 后重试。'); return; }
        timer = setTimeout(() => fail('解析超时，请尝试较小的乐谱。'),18000);
        // Always fetch through the main WebView's allowlist, including on WebViews
        // which do not forward subrequests from a dedicated worker to the app.
        let bytes;
        try {
            const [library, parser, file] = await Promise.all([
                resource('alphaTab.min.js'), resource('parse.js'), resource('source')
            ]);
            bytes = file;
            const url = URL.createObjectURL(new Blob([library, '\n;\n', parser], {type:'text/javascript'}));
            try { worker = new Worker(url); } finally { URL.revokeObjectURL(url); }
        } catch (_) { fail('无法读取乐谱，请重新打开或更新 Android 系统 WebView。'); return; }
        worker.onerror = () => fail('解析组件无法启动，请更新 Android 系统 WebView。');
        worker.onmessage = e => {
            worker.terminate(); worker = null;
            if (e.data.error) fail(e.data.error);
            else loaded(e.data.score, initial, e.data.ticks);
        };
        worker.postMessage(bytes,[bytes]);
    }
    // Anchor the cursor at the actual printed notes, interpolating only inside the measure.
    // Sparse notes, tied notes and a whole bar of rests still occupy their full written time.
    function anchors(box) {
        if (cached.has(box.index)) return cached.get(box.index);
        const r = box.visualBounds, end = r.x + r.w;
        const bar = meta.bars[box.index];
        const count = meta.ticks[box.index] > 0 ? meta.ticks[box.index] / 960 : 4 * bar[0] / bar[1];
        const points = new Map();
        for (const staff of box.bars) for (const b of staff.beats) {
            const pos = b.beat.displayStart / 960;
            if (pos < 0 || pos >= count || !Number.isFinite(b.onNotesX)) continue;
            if (!points.has(pos)) points.set(pos,Math.min(end,Math.max(r.x,b.onNotesX)));
        }
        const sorted = Array.from(points.entries()).sort((a,b) => a[0]-b[0]);
        if (!sorted.length || sorted[0][0] > 0) sorted.unshift([0,r.x+3]);
        // A lone pickup can be to the right of a clef and a time
        // signature. Keep its printed position, even on a very short bar.
        sorted.push([count,end]);
        cached.set(box.index,sorted);
        return sorted;
    }
    function xAt(box,beat) { return GpFlow.interpolate(anchors(box),beat); }
    function hide() {
        area.style.display = line.style.display = 'none';
        scrollTarget = -1;
    }
    function mark(r) {
        if (!r) return hide();
        Object.assign(area.style,{display:'block',left:r.x+'px',top:r.y+'px',width:r.w+'px',height:r.h+'px'});
        Object.assign(line.style,{display:'block',left:r.line+'px',top:r.y+'px',height:r.h+'px'});
    }
    function paint() {
        if (!ready) return;
        const frame = tick || {bar:-1,follow:false};
        const follow = frame.follow && !userDrag;
        if (ribbon) {
            try {
                const t = performance.now()-tickTime;
                // Fill the display frames between Android clock samples. Never
                // extrapolate across a bar, loop boundary, pause or lost clock.
                let dt = 0;
                if (follow && frame.period > 0 && frame.bar >= 0) {
                    const remain = meta.ticks[frame.bar]/960 - frame.beat;
                    const path = ribbon.path;
                    const from = path.starts[path.visit(frame.bar,frame.visit)] + frame.beat;
                    const end = frame.loop ? frame.loop[1]-from : Infinity;
                    dt = Math.max(0,Math.min(Math.min(t,42)/frame.period,remain-.0001,end-.0001));
                }
                mark(ribbon.draw(frame,follow,dt));
                cancelAnimationFrame(animation);
                if (follow && frame.period > 0 && t < 42) animation = requestAnimationFrame(paint);
            } catch (_) { fallback(); }
            return;
        }
        if (frame.bar < 0) {
            if (follow && frame.waiting) reveal(0);
            return hide();
        }
        const box = boxAt(frame.bar);
        if (!box) {
            if (scrollTarget !== -2) { hide(); send({type:'noBounds'}); scrollTarget = -2; }
            return;
        }
        const r = box.visualBounds, x = xAt(box,frame.beat);
        if (scrollTarget !== frame.bar) {
            mark({x:r.x,y:r.y,w:r.w,h:r.h,line:x});
            scrollTarget = frame.bar;
        } else line.style.left = x+'px';
        if (follow) {
            const top = r.y-scrollY;
            const target = Math.max(0,r.y-Math.max(6,(innerHeight-r.h)*.25));
            const y = top < 4 || top + r.h > innerHeight*.89 ? target : scrollY;
            const left = x < scrollX || x > scrollX+innerWidth-8 ? Math.max(0,x-innerWidth*.25) : scrollX;
            if (Math.abs(y-scrollY)>2 || Math.abs(left-scrollX)>1) window.scrollTo(left,y);
        }
    }
    function reveal(bar) {
        if (!ready) { pendingReveal = bar; return; }
        pendingReveal = -1;
        const b = boxAt(bar);
        if (!b) return;
        if (ribbon) {
            ribbon.place(bar,-1,0,.16);
            if (!tick?.follow || userDrag) paint();
        } else window.scrollTo(Math.max(0,b.visualBounds.x-18),Math.max(0,b.visualBounds.y-26));
    }
    function pan(dx,dy) {
        if (!ready) return;
        if (!userDrag) { userDrag=true; send({type:'browse'}); }
        if (ribbon) { ribbon.pan(dx); paint(); }
        else window.scrollBy(dx,dy);
    }
    function select(x,y) {
        if (!ready || performance.now()<suppressTapUntil) return;
        const hit = ribbon?.hit(x);
        if (ribbon && !hit) return;
        const first = hit ? hit.bar : 0;
        for (let i=first; i<(hit?first+1:boxes.length); i++) {
            const b = boxes[i];
            if (!b) continue;
            const r = b.realBounds;
            if (!hit && (x<r.x || y<r.y || x>r.x+r.w || y>r.y+r.h)) continue;
            if (hit && (y<ribbon.top || y>ribbon.top+tiles.height*ribbon.scale)) break;
            const unit = 3840/meta.bars[i][1];
            let beat=0,dist=Infinity;
            for (let k=0;k<meta.bars[i][0] && k*unit<meta.ticks[i];k++) {
                const d=Math.abs(xAt(b,k*unit/960)-(hit?hit.x:x));
                if (d<dist) {dist=d;beat=k;}
            }
            send({type:'tap',bar:i,beat,visit:hit?hit.visit:-1});
            return;
        }
        send({type:'blank'});
    }
    function separation(t){ return Math.hypot(t[0].pageX-t[1].pageX,t[0].pageY-t[1].pageY); }
    let lastTouch, zoomFocus;
    document.addEventListener('touchstart',e=>{
        const touches=e.touches;
        if (touches.length===2) {
            pinch=separation(touches); targetZoom=zoom; dragStart=null;
            zoomFocus=capture((touches[0].clientX+touches[1].clientX)/(2*innerWidth),
                (touches[0].clientY+touches[1].clientY)/(2*innerHeight));
        } else if (touches.length===1) dragStart=lastTouch=touches[0];
    },{passive:true});
    document.addEventListener('touchmove',e=>{
        if (pinch && e.touches.length===2) {
            if (e.cancelable)e.preventDefault();
            targetZoom=Math.round(Math.min(180,Math.max(55,zoom*separation(e.touches)/pinch)));
        } else if (dragStart && e.touches.length===1) {
            const t=e.touches[0];
            if (Math.hypot(t.clientX-dragStart.clientX,t.clientY-dragStart.clientY)>8 || lastTouch!==dragStart) {
                if (ribbon) {
                    if(e.cancelable)e.preventDefault();
                    pan(lastTouch.clientX-t.clientX,0);
                } else if(!userDrag) { userDrag=true; send({type:'browse'}); }
                lastTouch=t;
                suppressTapUntil=performance.now()+300;
            }
        }
    },{passive:false});
    function touchEnd() {
        if (pinch) suppressTapUntil=performance.now()+350;
        if (pinch && Math.abs(targetZoom-zoom)>2) {
            fingerAnchor=zoomFocus;
            send({type:'zoom',value:targetZoom});
        }
        pinch=0; dragStart=lastTouch=zoomFocus=null;
    }
    document.addEventListener('touchend',touchEnd);
    document.addEventListener('touchcancel',touchEnd);
    document.addEventListener('click',e=>select(e.pageX,e.pageY));
    document.addEventListener('wheel',e=>{
        if (ribbon) {
            if (e.cancelable) e.preventDefault();
            pan(Math.abs(e.deltaX)>Math.abs(e.deltaY)?e.deltaX:e.deltaY,0);
        } else if (!userDrag) { userDrag=true;send({type:'browse'}); }
    },{passive:false});
    addEventListener('message', e=>{
        if (port || e.data!=='gp-start' || !e.ports.length) return;
        port=e.ports[0];
        port.onmessage = event => {
            try{
                const msg=JSON.parse(event.data);
                if (msg.type==='load') load(msg);
                else if (msg.type==='render') render(msg.track,msg.zoom,msg.profile,msg.layout,msg.x,msg.y);
                else if (msg.type==='course') {
                    order=msg.order;
                    manual=msg.manual;
                    if (manual && horizontal && layout==='AUTO') typeset(false);
                    else if (ready && horizontal) {
                        if (!mountRibbon()) return fallback();
                        paint();
                    }
                } else if (msg.type==='frame') {
                    if (msg.resume) userDrag=false;
                    tick=msg;
                    tickTime=performance.now();
                    paint();
                } else if (msg.type==='pan') pan(msg.x,msg.y);
                else if (msg.type==='reveal') reveal(msg.bar);
            }catch(_){fail('乐谱显示出错，请重新打开。');}
        };
        port.start();
        send({type:'hello'});
    });
})();
