// One transferred message port, scoped to the private appassets origin. No Java objects exposed.
'use strict';
(function () {
    const el = id => document.getElementById(id);
    const scoreBox = el('score'), area = el('area'), line = el('line');
    let port, api, worker, score, meta, tick, selected = 0, zoom = 100, ready = false;
    let scrollTarget = -1, userDrag = false, timer, dragStart, pinch, targetZoom;
    let pendingReveal = -1, suppressTapUntil = 0;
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
        const bars = doc.masterBars.map((m, i) => {
            if (m.tempoAutomations && m.tempoAutomations.some(a => Math.abs(a.value - doc.tempo) > 0.01)) changedAt(i);
            // A non-zero reason is displayed only in score settings. See GpChart.
            const reason = m.isFreeTime ? 2 : m.fermata && m.fermata.size ? 3 :
                m.directions && m.directions.size ? 4 : m.alternateEndings > 0 ? 5 :
                ticks[i] < 0 ? 6 : ticks[i] > 0 ? 0 : 1;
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
    let resizeTimer;
    window.addEventListener('resize', () => {
        clearTimeout(resizeTimer);
        resizeTimer=setTimeout(() => {
            if (!api || !score) return;
            const size=zoom/100*pageScale();
            if (Math.abs(size-api.settings.display.scale)<.002) return;
            render(selected,zoom,profileMode);
        },135);
    });
    let profileMode=0;
    function render(choice, size, profile) {
        profileMode=profile;
        selected = Math.min(Math.max(choice, 0), score.tracks.length - 1);
        zoom = Math.min(180, Math.max(55, size));
        ready = false;
        area.style.display = line.style.display = 'none';
        scrollTarget = -1;
        const track = meta.tracks[selected];
        // Match a staff to a short viewport when the transport is permanently visible.
        // The user's zoom remains relative to this reference size.
        api.settings.display.scale = zoom / 100 * pageScale();
        api.settings.display.staveProfile = track.canTab && profile === 1 ? alphaTab.StaveProfile.Tab
            : track.canTab && profile === 2 ? alphaTab.StaveProfile.ScoreTab : alphaTab.StaveProfile.Default;
        api.updateSettings();
        api.renderScore(score,[selected]);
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
            api.error.on(() => fail('无法绘制这份谱，请重试或换一份文件。'));
            let first = true;
            api.renderFinished.on(() => {
                requestAnimationFrame(() => {
                    if (!api.boundsLookup || !api.boundsLookup.findMasterBarByIndex(0)) {
                        fail('无法定位谱面，请换一份文件或更新 Android 系统 WebView。'); return;
                    }
                    ready = true;
                    clearTimeout(timer);
                    if (first) { first = false; send(meta); }
                    send({type:'ready', track:selected});
                    scrollTarget = -1;
                    if (tick) paint(tick);
                    if (pendingReveal >= 0) reveal(pendingReveal);
                });
            });
            render(initial.track,initial.zoom,initial.profile);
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
        const end = box.visualBounds.x + box.visualBounds.w;
        const count = meta.ticks[box.index] / 960;
        const points = new Map();
        for (const bar of box.bars) for (const b of bar.beats) {
            const pos = b.beat.displayStart / 960;
            if (pos < 0 || pos >= count || !Number.isFinite(b.onNotesX)) continue;
            if (!points.has(pos)) points.set(pos, b.onNotesX);
        }
        const sorted = Array.from(points.entries()).sort((a,b) => a[0] - b[0]);
        if (!sorted.length || sorted[0][0] > 0) sorted.unshift([0,box.visualBounds.x + 3]);
        if (sorted.length === 1) sorted[0][1] = Math.min(sorted[0][1], box.visualBounds.x+box.visualBounds.w*.22);
        sorted.push([count,end]);
        return sorted;
    }
    function xAt(box, beat) {
        const a=anchors(box);
        for(let i=1;i<a.length;i++) if(beat<=a[i][0]){
            const [from,x]=a[i-1], [to,y]=a[i];
            return x+(y-x)*(beat-from)/(to-from);
        }
        return a[a.length-1][1];
    }
    function paint(frame) {
        tick=frame;
        if(!ready) return;
        if(frame.bar<0) { area.style.display=line.style.display='none'; scrollTarget=-1; return; }
        const box = api.boundsLookup.findMasterBarByIndex(frame.bar);
        if(!box) {
            area.style.display=line.style.display='none';
            if (scrollTarget !== -2) { send({type:'noBounds'}); scrollTarget=-2; }
            return;
        }
        const r=box.visualBounds, x=xAt(box,frame.beat);
        if (scrollTarget !== frame.bar) {
            Object.assign(area.style,{display:'block',left:r.x+'px',top:r.y+'px',width:r.w+'px',height:r.h+'px'});
            Object.assign(line.style,{display:'block',top:r.y+'px',height:r.h+'px'});
            scrollTarget=frame.bar;
        }
        line.style.left=x+'px';
        if (frame.follow && !userDrag) {
            const top = r.y - window.scrollY;
            if (top < 4 || top + r.h > window.innerHeight * .89) {
                const target=Math.max(0,r.y-Math.max(6, (window.innerHeight-r.h)*.25));
                if(Math.abs(target-window.scrollY)>4) window.scrollTo(window.scrollX,target);
            }
            if (x < window.scrollX || x > window.scrollX+innerWidth-8) window.scrollTo(Math.max(0,x-innerWidth*.25),window.scrollY);
        }
    }
    function reveal(bar) {
        if (!ready) { pendingReveal = bar; return; }
        pendingReveal = -1;
        const box = api.boundsLookup.findMasterBarByIndex(bar);
        if (box) window.scrollTo(0, Math.max(0, box.visualBounds.y - 26));
    }
    function select(x,y) {
        if(!ready || performance.now() < suppressTapUntil) return;
        for(let i=0;i<meta.bars.length;i++){
            const box=api.boundsLookup.findMasterBarByIndex(i);
            if(!box) continue;
            const r=box.realBounds;
            if(x<r.x || y<r.y || x>r.x+r.w || y>r.y+r.h) continue;
            let beat=0, dist=Infinity;
            // Frames use quarter notes. Taps select the original printed beat.
            const unit = 3840 / meta.bars[i][1];
            for(let b=0;b<meta.bars[i][0] && b*unit<meta.ticks[i];b++){
                const d=Math.abs(xAt(box,b*unit/960)-x);
                if(d<dist){ dist=d; beat=b; }
            }
            send({type:'tap',bar:i,beat:beat});return;
        }
        send({type:'blank'});
    }
    function separation(t){ return Math.hypot(t[0].pageX-t[1].pageX,t[0].pageY-t[1].pageY); }
    document.addEventListener('touchstart',e=>{
        if(e.touches.length===2){pinch=separation(e.touches);targetZoom=zoom;dragStart=null;}
        else if(e.touches.length===1){ dragStart=e.touches[0]; }
    },{passive:true});
    document.addEventListener('touchmove',e=>{
        if(pinch && e.touches.length===2) {
            if(e.cancelable)e.preventDefault();
            targetZoom=Math.round(Math.min(180,Math.max(55,zoom*separation(e.touches)/pinch)));
        } else if(dragStart && e.touches.length===1 && Math.hypot(e.touches[0].clientX-dragStart.clientX,e.touches[0].clientY-dragStart.clientY)>8){
            dragStart=null;
            if(!userDrag){userDrag=true;send({type:'browse'});}
        }
    },{passive:false});
    function touchEnd(){
        if(pinch) suppressTapUntil=performance.now()+350;
        if(pinch && Math.abs(targetZoom-zoom)>2)send({type:'zoom',value:targetZoom});
        pinch=0;dragStart=null;
    }
    document.addEventListener('touchend',touchEnd);
    document.addEventListener('touchcancel',touchEnd);
    document.addEventListener('click',e=>select(e.pageX,e.pageY));
    document.addEventListener('wheel',()=>{if(!userDrag){userDrag=true;send({type:'browse'});}},{passive:true});
    addEventListener('message', e=>{
        if (port || e.data!=='gp-start' || !e.ports.length) return;
        port=e.ports[0];
        port.onmessage = event => {
            try{
                const msg=JSON.parse(event.data);
                if (msg.type==='load') load(msg);
                else if(msg.type==='render') render(msg.track,msg.zoom,msg.profile);
                else if(msg.type==='frame'){
                    if(msg.resume)userDrag=false;
                    paint(msg);
                } else if(msg.type==='reveal') reveal(msg.bar);
            }catch(_){fail('乐谱显示出错，请重新打开。');}
        };
        port.start();
        send({type:'hello'});
    });
})();
