#include "../../Support/BandKit.h"
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>

// A fixed pool caps memory for long videos. A reader pins a page for the current
// render only. A producer may replace any other page without stalling the render.
enum { PAGES = 28, TAIL = 3360 };
typedef struct {
    atomic_int inUse;
    atomic_llong asset, block;
    float pcm[IB_BLOCK * 2];
} Page;

struct IBMixer {
    atomic_int updating;
    IBParams requested, active;
    double filtered;
    Page page[PAGES];
    int cursor;
    float tone[2][TAIL];
    atomic_uint misses;
};

static void tone(float *out, double freq, double decay, int frames) {
    const double pi = 3.141592653589793;
    double peak = 0.000001;
    for (int i = 0; i < frames; i++) {
        double t = (double)i / IB_RATE;
        double angle = t * 2 * pi * freq;
        double env = fmin(i / 48.0, 1) * fmin((frames - i) / 144.0, 1) * exp(-t / decay);
        out[i] = (float)((sin(angle) + .45 * sin(2.76 * angle) + .2 * sin(5.4 * angle)) * env);
        peak = fmax(peak, fabs(out[i]));
    }
    for (int i = 0; i < frames; i++) out[i] *= (float)(.90 / peak);
}

IBMixer *ib_create(void) {
    IBMixer *m = calloc(1, sizeof *m);
    if (!m) return NULL;
    atomic_init(&m->updating, 0);
    atomic_init(&m->misses, 0);
    for (int i = 0; i < PAGES; ++i) {
        atomic_init(&m->page[i].asset, 0);
        atomic_init(&m->page[i].block, -1);
        atomic_init(&m->page[i].inUse, 0);
    }
    tone(m->tone[0], 1400, .012, 2640);
    tone(m->tone[1], 2000, .016, TAIL);
    return m;
}

void ib_destroy(IBMixer *m) { free(m); }

void ib_schedule(IBMixer *m, const IBParams *state) {
    // The producer is not a real-time thread. The audio thread only tries once.
    while (atomic_exchange_explicit(&m->updating, 1, memory_order_acquire)) {}
    m->requested = *state;
    atomic_store_explicit(&m->updating, 0, memory_order_release);
}

static bool matches(const Page *page, int64_t asset, int64_t block) {
    return atomic_load_explicit(&page->asset, memory_order_relaxed) == asset &&
           atomic_load_explicit(&page->block, memory_order_relaxed) == block;
}

bool ib_has(const IBMixer *m, int64_t asset, int64_t block) {
    for (int i = 0; i < PAGES; ++i) if (matches(&m->page[i], asset, block)) return true;
    return false;
}

bool ib_store(IBMixer *m, int64_t asset, int64_t block, const float *samples) {
    if (asset <= 0 || block < 0 || !samples) return false;
    if (ib_has(m, asset, block)) return true;
    for (int i = 0; i < PAGES; ++i) {
        Page *page = &m->page[m->cursor];
        m->cursor = (m->cursor + 1) % PAGES;
        int freePage = 0;
        if (!atomic_compare_exchange_strong(&page->inUse, &freePage, 1)) continue;
        memcpy(page->pcm, samples, sizeof page->pcm);
        atomic_store(&page->asset, asset);
        atomic_store(&page->block, block);
        atomic_store(&page->inUse, 0);
        return true;
    }
    return false;
}

static Page *pin(IBMixer *m, int64_t asset, int64_t block) {
    for (int i = 0; i < PAGES; ++i) {
        Page *page = &m->page[i];
        if (!matches(page, asset, block)) continue;
        int freePage = 0;
        if (!atomic_compare_exchange_strong(&page->inUse, &freePage, 1)) continue;
        if (matches(page, asset, block)) return page;
        atomic_store(&page->inUse, 0);
    }
    return NULL;
}

static void unpin(Page *p) { if (p) atomic_store(&p->inUse, 0); }
static float soft(float x) {
    if (!isfinite(x)) return 0;
    if (fabsf(x) <= .8f) return x;
    return copysignf(1.0f - .04f / (fabsf(x) - .6f), x);
}

uint32_t ib_misses(const IBMixer *m) { return atomic_load(&m->misses); }

void ib_render(IBMixer *m, int64_t localUs, uint32_t n, float *left, float *right) {
    int unlocked = 0;
    if (atomic_compare_exchange_strong_explicit(&m->updating, &unlocked, 1, memory_order_acquire, memory_order_relaxed)) {
        if (!m->active.running || m->active.epoch != m->requested.epoch)
            m->filtered = (double)m->requested.localMinusHost;
        m->active = m->requested;
        atomic_store_explicit(&m->updating, 0, memory_order_release);
    }
    const IBParams *p = &m->active;
    if (!p->running || p->step < 1 || p->meter < 1) {
        memset(left, 0, n * sizeof(float));
        memset(right, 0, n * sizeof(float));
        return;
    }
    const double usPerFrame = 1000000.0 / IB_RATE;
    double cap = fmin(2000, n * usPerFrame * .4);
    double drift = (double)p->localMinusHost - m->filtered;
    if (fabs(drift) > 100000) m->filtered = (double)p->localMinusHost;
    else m->filtered += fmin(cap, fmax(-cap, drift));
    double base = (double)(localUs + p->compensation - p->startsAt + p->origin) - m->filtered;
    Page *page = NULL;
    int64_t current = -1;
    for (uint32_t i = 0; i < n; ++i) {
        double us = base + i * usPerFrame;
        int64_t music = p->musicFrom, clicks = p->clicksFrom, target = p->target;
        if (p->repeatEnd > p->repeatFrom && us >= p->repeatEnd) {
            us = p->repeatFrom + fmod(us - p->repeatEnd, (double)(p->repeatEnd - p->repeatFrom));
            music = clicks = p->repeatFrom;
            target = p->repeatTarget;
        }
        float l = 0, r = 0;
        if (p->roomRunning && p->clicks > 0 && us >= clicks && (!p->countOnly || us < target)) {
            int64_t beat = (int64_t)floor((us + .999999) / p->step);
            double onset = floor(beat * p->step);
            int sample = (int)floor((us - onset) / usPerFrame);
            if (onset >= clicks && sample >= 0 && sample < TAIL)
                l = r = p->clicks * m->tone[!p->noAccent && beat % p->meter == 0][sample];
        }
        double elapsed = (double)(localUs + p->compensation - p->freeStarts) + i * usPerFrame;
        bool active = p->independent ? p->fileRunning && elapsed >= 0 : p->roomRunning && us >= music;
        if (p->asset > 0 && p->media > 0 && active) {
            double position = p->independent ? p->freePoint + elapsed : p->fileOrigin + (us - p->scoreOrigin) * p->speed;
            double frame = position / usPerFrame;
            if (frame >= 0 && position < p->fileEnd) {
                int64_t k = (int64_t)floor(frame);
                int64_t block = k / IB_BLOCK;
                if (block != current) {
                    unpin(page);
                    current = block;
                    page = pin(m, p->asset, block);
                    if (!page) atomic_fetch_add_explicit(&m->misses, 1, memory_order_relaxed);
                }
                if (page) {
                    int a = (int)(k % IB_BLOCK) * 2;
                    int b = a < IB_BLOCK * 2 - 2 ? a + 2 : a;
                    float mix = (float)(frame - k);
                    l += p->media * (page->pcm[a] + mix * (page->pcm[b] - page->pcm[a]));
                    r += p->media * (page->pcm[a+1] + mix * (page->pcm[b+1] - page->pcm[a+1]));
                }
            }
        }
        left[i] = soft(l);
        right[i] = soft(r);
    }
    unpin(page);
}
