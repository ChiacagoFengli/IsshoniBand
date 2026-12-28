#include "../Support/BandKit.h"
#include <math.h>
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdio.h>
#include <string.h>

static float data[IB_BLOCK * 2], left[4800], right[4800];
static float peak(IBMixer *m, int64_t local) {
    ib_render(m, local, 4800, left, right);
    float x = 0;
    for (int i = 0; i < 4800; ++i) {
        assert(isfinite(left[i]) && fabsf(left[i]) <= 1.0f);
        x = fmaxf(x, fabsf(left[i]));
    }
    return x;
}

static void capture(void) {
    assert(ib_capture_create(0) == NULL);
    IBCapture *q = ib_capture_create(5);
    float input[8] = {1,9,2,9,3,9,4,9}, out[5] = {0};
    assert(q && ib_capture_push(q, input, 4, 2));
    assert(!ib_capture_push(q, input, 2, 2));
    assert(!ib_capture_pop(q, out, 5));
    assert(ib_capture_pop(q, out, 3));
    assert(out[0] == 1 && out[1] == 2 && out[2] == 3);
    assert(ib_capture_push(q, input, 4, 2));
    assert(!ib_capture_push(q, input, 1, 2));
    assert(ib_capture_pop(q, out, 5));
    assert(out[0] == 4 && out[1] == 1 && out[2] == 2 && out[3] == 3 && out[4] == 4);
    assert(!ib_capture_pop(q, out, 1));
    ib_capture_destroy(q);
}

int main(void) {
    capture();
    IBMixer *m = ib_create();
    assert(m);
    IBParams p = {.epoch=1, .localMinusHost=125000, .compensation=200000, .origin=-500000,
                  .startsAt=1000000, .musicFrom=-500000, .clicksFrom=-500000, .target=0,
                  .step=500000, .speed=1, .clicks=1, .media=1, .meter=4, .running=true, .roomRunning=true, .fileEnd=5000000};
    ib_schedule(m, &p);
    assert(peak(m, 825000) == 0);
    assert(peak(m, 925000) > .7f);
    assert(peak(m, 1025000) == 0);
    assert(peak(m, 1425000) > .7f);
    p.countOnly = true;
    ib_schedule(m, &p);
    assert(peak(m, 925000) > .7f && peak(m, 1425000) == 0);

    p.asset = 1;
    p.clicks = 0;
    ib_schedule(m, &p);
    for (int i = 0; i < IB_BLOCK; ++i) {
        data[2*i] = .4f;
        data[2*i+1] = -.4f;
    }
    assert(ib_store(m, 1, 0, data));
    assert(peak(m, 1325000) == 0);
    assert(fabsf(peak(m, 1425000) - .4f) < .0001f);
    assert(right[1999] == -.4f);
    assert(ib_misses(m) == 0);
    p.repeatEnd = 500000;
    p.repeatTarget = 0;
    p.repeatFrom = -500000;
    ib_schedule(m, &p);
    assert(peak(m, 1925000) == 0);
    assert(peak(m, 2425000) == .4f);
    p.asset = 2;
    ib_schedule(m, &p);
    assert(peak(m, 2425000) == 0 && ib_misses(m) == 1);
    p.roomRunning = false;
    p.independent = p.fileRunning = true;
    p.freeStarts = 3000000;
    p.freePoint = 0;
    p.asset = 1;
    ib_schedule(m, &p);
    assert(peak(m, 2700000) == 0);
    assert(peak(m, 2800000) == .4f);
    p.running = false;
    ib_schedule(m, &p);
    assert(peak(m, 2425000) == 0);
    ib_destroy(m);
    puts("Audio render checks passed");
    return 0;
}
