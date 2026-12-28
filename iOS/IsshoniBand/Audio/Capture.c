#include "../../Support/BandKit.h"
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

// Single producer (input tap), single consumer (pitch worker). Capture never
// allocates, waits for the worker, or enqueues an unbounded chain of blocks.
struct IBCapture {
    atomic_uint in, out;
    uint32_t size;
    float data[];
};

IBCapture *ib_capture_create(uint32_t capacity) {
    if (capacity < 1 || capacity > 384000) return NULL;
    IBCapture *q = calloc(1, sizeof *q + (capacity + 1) * sizeof(float));
    if (q) {
        atomic_init(&q->in, 0);
        atomic_init(&q->out, 0);
        q->size = capacity + 1;
    }
    return q;
}

void ib_capture_destroy(IBCapture *q) { free(q); }

bool ib_capture_push(IBCapture *q, const float *source, uint32_t frames, uint32_t stride) {
    if (!q || !source || !stride || stride > 256 || frames >= q->size) return false;
    uint32_t pos = atomic_load_explicit(&q->in, memory_order_relaxed);
    uint32_t tail = atomic_load_explicit(&q->out, memory_order_acquire);
    uint32_t freeFrames = (tail + q->size - pos - 1) % q->size;
    if (frames > freeFrames) return false;
    for (uint32_t i = 0; i < frames; i++) {
        q->data[pos] = source[i * stride];
        if (++pos == q->size) pos = 0;
    }
    atomic_store_explicit(&q->in, pos, memory_order_release);
    return true;
}

bool ib_capture_pop(IBCapture *q, float *dest, uint32_t frames) {
    if (!q || !dest || frames >= q->size) return false;
    uint32_t pos = atomic_load_explicit(&q->out, memory_order_relaxed);
    uint32_t head = atomic_load_explicit(&q->in, memory_order_acquire);
    if (frames > (head + q->size - pos) % q->size) return false;
    uint32_t n = q->size - pos;
    if (n > frames) n = frames;
    memcpy(dest, q->data + pos, n * sizeof(float));
    if (frames > n) memcpy(dest + n, q->data, (frames - n) * sizeof(float));
    atomic_store_explicit(&q->out, (pos + frames) % q->size, memory_order_release);
    return true;
}
