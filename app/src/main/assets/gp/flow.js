// Horizontal concert view. Keep the score in alphaTab's own layout, then
// compose only the visible visits. All distances before painting are CSS pixels
// at the renderer's scale. All times are performed quarter notes, not bars.
'use strict';
const GpFlow = (() => {
    const clamp = (x, lo, hi) => Math.max(lo, Math.min(hi, x));
    function before(a, n) {
        let lo = 0, hi = a.length - 1;
        while (hi - lo > 1) {
            const m = (lo + hi) >> 1;
            if (a[m] <= n) lo = m;
            else hi = m;
        }
        return lo;
    }
    function interpolate(points, value, axis = 0) {
        const out = 1 - axis;
        if (value <= points[0][axis]) return points[0][out];
        for (let i = 1; i < points.length; i++) {
            const a = points[i - 1], b = points[i];
            if (value <= b[axis] && b[axis] > a[axis])
                return a[out] + (b[out] - a[out]) * (value - a[axis]) / (b[axis] - a[axis]);
        }
        return points[points.length - 1][out];
    }

    // alphaTab's HTML5 renderer publishes one layout record per lazy fragment.
    // Keep a bounded working set, even if the score has thousands of measures.
    class Tiles {
        constructor(api) {
            this.renderer = api.renderer;
            this.reset();
            this.renderer.partialLayoutFinished.on(part => {
                if (part.firstMasterBarIndex < 0 || !(part.width > 0 && part.height > 0)) return;
                this.height = Math.max(this.height, part.y + part.height);
                for (let i = part.firstMasterBarIndex; i <= part.lastMasterBarIndex; i++) this.bars[i] = part;
            });
            this.renderer.partialRenderFinished.on(part => {
                let c = part.renderResult;
                if (!this.enabled || !(c instanceof HTMLCanvasElement) || !c.width || !c.height) return;
                if (this.bars[part.firstMasterBarIndex]?.id !== part.id) return;
                // A zoomed double staff on a high-DPI phone can be much
                // larger than the viewport. Cache at its final display size
                // without altering the renderer's own canvases.
                if (this.density && c.width > part.width * this.density * 1.1) {
                    const scaled = document.createElement('canvas');
                    scaled.width = Math.max(1, Math.ceil(part.width * this.density));
                    scaled.height = Math.max(1, Math.ceil(part.height * this.density));
                    scaled.getContext('2d').drawImage(c,0,0,scaled.width,scaled.height);
                    c = scaled;
                }
                const old = this.pool.get(part.id);
                if (old) this.pixels -= old.width * old.height;
                this.pool.delete(part.id);
                this.pool.set(part.id, c);
                this.pixels += c.width * c.height;
                while (this.pool.size > 2 && (this.pool.size > this.capacity || this.pixels > 6000000)) {
                    const id = this.pool.keys().next().value, image = this.pool.get(id);
                    this.pool.delete(id);
                    this.pixels -= image.width * image.height;
                }
            });
        }
        reset(horizontal = false) {
            this.bars = [];
            this.pool = new Map();
            this.pixels = this.height = 0;
            this.enabled = horizontal;
            this.density = 0;
            this.capacity = 8;
        }
        get(part) {
            if (!part) return null;
            if (!this.pool.has(part.id)) this.renderer.renderResult(part.id);
            const result = this.pool.get(part.id);
            if (result) {
                this.pool.delete(part.id);
                this.pool.set(part.id, result);
            }
            return result;
        }
    }

    class Path {
        constructor(meta, order, boxes, anchors) {
            this.order = order;
            this.widths = [0];
            this.starts = [0];
            this.passes = [];
            this.firstVisit = [];
            this.boxes = boxes;
            this.notes = boxes.map(anchors);
            this.play = [];
            const count = [];
            let ticks = 0;
            for (let v = 0; v < order.length; v++) {
                const b = order[v], r = boxes[b].visualBounds;
                if (this.firstVisit[b] === undefined) this.firstVisit[b] = v;
                this.passes[v] = count[b] = (count[b] || 0) + 1;
                this.widths.push(this.widths[v] + r.w);
                ticks += meta.ticks[b] > 0 ? meta.ticks[b] : 3840 * meta.bars[b][0] / meta.bars[b][1];
                this.starts.push(ticks / 960);
            }
            // Interpolate to the next first note, not to the bar line then
            // instantly across the space for accidentals and repeat marks.
            for (let v = 0; v < order.length; v++) {
                const b = order[v], n = order[v + 1], pts = this.notes[b].slice();
                if (n !== undefined) pts[pts.length - 1] = [pts[pts.length - 1][0],
                    boxes[b].visualBounds.x + boxes[b].visualBounds.w +
                    this.notes[n][0][1] - boxes[n].visualBounds.x];
                this.play.push(pts);
            }
            this.length = this.starts[order.length];
            this.width = this.widths[order.length];
        }
        visit(bar, requested) {
            return this.order[requested] === bar ? requested : this.firstVisit[bar];
        }
        x(time) {
            if (time >= this.length) return this.width;
            const v = before(this.starts, Math.max(0, time));
            return this.widths[v] + interpolate(this.play[v], time - this.starts[v])
                - this.boxes[this.order[v]].visualBounds.x;
        }
        // At a loop cut leave room for the leading half of the note head.
        edge(t) {
            if (t <= 0) return 0;
            if (t >= this.length) return this.width;
            const v = before(this.starts, t);
            if (t - this.starts[v] < .0001) return this.widths[v];
            // Use the printed end here. The animated cursor can already
            // be crossing a following repeat sign during the last note.
            const bar = this.order[v], r = this.boxes[bar].visualBounds;
            const pos = interpolate(this.notes[bar], t - this.starts[v]) - r.x;
            return this.widths[v] + clamp(pos - 7, 0, r.w);
        }
        cycle(frame) {
            const l = frame.loop;
            if (!l || l[1] > this.length + .0001 || l[0] >= l[1] || l[0] < 0) return null;
            const a = this.edge(l[0]), b = this.edge(l[1]);
            if (b - a < 8) return null;
            return { a, b, target: this.edge(l[2]), wrapped: !!frame.wrapped };
        }
        // A symmetric filter smooths camera velocity. The playhead still reads
        // the exact current note position. No easing or drift after seeks.
        camera(time) {
            let x = 0;
            for (let i = -6; i <= 6; i++) x += this.x(time + i * .12) * (7 - Math.abs(i));
            return x / 49;
        }
        // Return a bounded sequence of visible source slices. Loop B may fall
        // inside a measure. Its next slice starts at the real count-in origin.
        slices(left, right, cycle) {
            const slices = [];
            let dest = left, src = left;
            if (cycle && (src >= cycle.b || (cycle.wrapped && src < cycle.a))) {
                const w = cycle.b - cycle.a;
                src = cycle.a + ((src - cycle.a) % w + w) % w;
                if (cycle.b - src < .000001) src = cycle.a;
            }
            while (dest < right - .001 && slices.length < 128) {
                if (src >= this.width) break;
                const v = before(this.widths, src);
                const bar = this.order[v];
                const limit = Math.min(this.widths[v + 1], cycle ? cycle.b : this.width);
                const w = Math.min(limit - src, right - dest);
                if (!(w > 0)) break;
                const local = src - this.widths[v];
                slices.push({ v, bar, local, w, dest, src, source: this.boxes[bar].visualBounds.x + local });
                dest += w;
                // Walk the exact source boundaries. Recomputing a modulus
                // at each seam can round back into the previous bar.
                src = cycle && limit === cycle.b ? cycle.a : limit;
            }
            return slices;
        }
    }

    class Ribbon {
        constructor(canvas, tiles, meta, order, boxes, anchors) {
            this.canvas = canvas;
            this.tiles = tiles;
            this.meta = meta;
            this.path = new Path(meta, order, boxes, anchors);
            this.left = 0;
            this.spans = [];
            this.ctx = canvas.getContext('2d', {alpha:false});
            const dpr = Math.min(devicePixelRatio || 1, 2.5, Math.sqrt(3600000 / (innerWidth * innerHeight)));
            canvas.width = Math.max(1, Math.round(innerWidth * dpr));
            canvas.height = Math.max(1, Math.round(innerHeight * dpr));
            canvas.style.width = innerWidth + 'px';
            canvas.style.height = innerHeight + 'px';
            this.ctx.setTransform(canvas.width / innerWidth, 0, 0, canvas.height / innerHeight, 0, 0);
            const band = innerHeight > 138 ? 19 : 0;
            this.label = band;
            this.scale = Math.min(1, (innerHeight - band - 2) / Math.max(1, tiles.height));
            tiles.density = this.scale * canvas.width / innerWidth;
            this.width = innerWidth / this.scale;
            this.top = band + (innerHeight - band - tiles.height * this.scale) * .5;
            this.begin = -boxes[0].visualBounds.x;
            this.end = Math.max(this.begin, this.path.width - this.width * .72);
            this.left = this.begin;
        }
        place(bar, visit, beat, fraction = .3) {
            const path = this.path, v = path.visit(bar, visit);
            if (v === undefined) return;
            this.left = clamp(path.x(path.starts[v] + beat) - fraction * this.width, this.begin, this.end);
        }
        pan(dx) {
            this.left = clamp(this.left + dx / this.scale, this.begin, this.end);
        }
        hit(x) {
            const cx = this.left + x / this.scale;
            const part = this.spans.find(s => cx >= s.dest && cx < s.dest + s.w);
            if (!part) return null;
            return {bar:part.bar, visit:part.v, x:part.source + cx - part.dest};
        }
        draw(frame, follow, advance) {
            const p = this.path, v = frame.bar >= 0 ? p.visit(frame.bar, frame.visit) : undefined;
            const time = v === undefined ? 0 : p.starts[v] + frame.beat + advance;
            let cycle = follow && v !== undefined ? p.cycle(frame) : null;
            if (cycle && time >= frame.loop[1]) cycle = null;
            if (follow && v !== undefined) {
                const x = p.camera(time);
                this.left = clamp(x - this.width * .3, cycle?.wrapped ? -this.width : this.begin,
                    cycle ? p.width : this.end);
            }
            if (follow && frame.waiting) this.left = this.begin;
            const left = this.left, scale = this.scale;
            const line = ((cycle ? Math.min(p.x(time),cycle.b) : p.x(time)) - left) * scale;
            const last = this.last;
            if (last && last.left === left && last.v === v && last.follow === follow &&
                last.a === cycle?.a && last.b === cycle?.b && last.wrapped === cycle?.wrapped &&
                last.target === cycle?.target) {
                return last.rect && {...last.rect, line};
            }
            const spans = p.slices(left, left + this.width, cycle);
            // Many short rests can fit at small zoom. Keep the working
            // set plus two look-ahead fragments, still under the pixel cap.
            this.tiles.capacity = clamp(new Set(spans.map(s=>this.tiles.bars[s.bar].id)).size + 2,8,32);
            const ctx = this.ctx;
            ctx.fillStyle = '#fff';
            ctx.fillRect(0, 0, innerWidth, innerHeight);
            let rect = null;
            for (const s of spans) {
                const part = this.tiles.bars[s.bar];
                const tile = this.tiles.get(part);
                if (!tile) throw new Error('missing score tile');
                // Reuse the original tile at each visit. Keep clipping local,
                // including the first system header and a partial A/B range.
                const sx = (s.source - part.x) * tile.width / part.width;
                const sw = s.w * tile.width / part.width;
                const dx = (s.dest - left) * scale;
                ctx.drawImage(tile, sx, 0, sw, tile.height, dx,
                    this.top + part.y * scale, s.w * scale + .25, part.height * scale);
                const r = p.boxes[s.bar].visualBounds;
                const loopEdge = cycle && Math.abs(s.src - cycle.a) < .01 && Math.abs(s.dest - s.src) > .01;
                const turn = s.v > 0 && p.order[s.v - 1] >= s.bar;
                const current = v === s.v && Math.abs(s.dest - s.src) < .01;
                if (current) {
                    const right = Math.min(s.dest - s.local + r.w, cycle ? cycle.b : p.width);
                    const start = Math.max(s.dest - s.local, cycle?.wrapped ? cycle.a : 0);
                    rect = {x:(start - left) * scale, y:this.top + r.y * scale,
                        w:(right - start) * scale, h:r.h * scale, line};
                }
                if (this.label && (loopEdge || s.local <= 0) && s.w * scale > 23) {
                    const mx = Math.max(0, dx - Math.min(s.local, 0) * scale);
                    const number = this.meta.numbers[s.bar];
                    const opening = s.v === 0 && !this.meta.tempoChange && this.meta.bpm > 0 && s.w * scale >= 64;
                    const label = loopEdge ? (cycle.a === cycle.target ? '↶ A' : '↶ 预备') :
                        turn && s.w * scale >= 86 ? '↶ ' + number + ' · 第 ' + p.passes[s.v] + ' 遍' :
                        opening ? number + '  ♩=' + this.meta.bpm : number;
                    ctx.font = '600 12px sans-serif';
                    ctx.fillStyle = loopEdge || turn ? '#007b72' : current ? '#0564a9' : '#536277';
                    ctx.fillText(label, mx + 4, Math.max(14,this.top - 4), Math.max(18, s.w * scale - 9));
                }
            }
            this.spans = spans;
            this.last = {left,v,follow,rect,a:cycle?.a,b:cycle?.b,wrapped:cycle?.wrapped,target:cycle?.target};
            // Prewarm a bounded distance ahead. Only distinct adjacent tiles
            // are requested, never an entire repeat or the full bitmap.
            if (follow && spans.length) {
                const next = p.slices(left + this.width, left + this.width + Math.min(320, this.width * .6), cycle);
                if (next.length) this.tiles.get(this.tiles.bars[next[0].bar]);
                if (cycle && p.widths[v + 1] + this.width >= cycle.b) {
                    this.tiles.get(this.tiles.bars[p.order[before(p.widths, cycle.a)]]);
                }
            }
            return rect;
        }
    }

    return {Tiles, Path, Ribbon, interpolate};
})();
