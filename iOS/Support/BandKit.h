#ifndef IB_BAND_KIT_H
#define IB_BAND_KIT_H

#include <stdint.h>
#include <stdbool.h>

// Fixed internal rate. AVAudioEngine handles conversion to the current route.
#define IB_RATE 48000
#define IB_BLOCK 24000
typedef struct IBMixer IBMixer;
typedef struct {
    int64_t epoch, localMinusHost, compensation;
    int64_t origin, startsAt, musicFrom, clicksFrom, target;
    int64_t repeatFrom, repeatTarget, repeatEnd;
    int64_t asset, fileOrigin, scoreOrigin;
    double step, speed;
    float clicks, media;
    int32_t meter;
    bool running, countOnly, noAccent;
} IBParams;

IBMixer *ib_create(void);
void ib_destroy(IBMixer *m);
void ib_schedule(IBMixer *m, const IBParams *state);
void ib_render(IBMixer *m, int64_t localUs, uint32_t n, float *left, float *right);
// Exactly one background producer. Frame indices are relative to file time zero.
bool ib_has(const IBMixer *m, int64_t asset, int64_t block);
bool ib_store(IBMixer *m, int64_t asset, int64_t block, const float *samples);
uint32_t ib_misses(const IBMixer *m);
#endif
