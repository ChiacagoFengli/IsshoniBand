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
    int64_t freePoint, freeStarts, fileEnd;
    float clicks, media;
    int32_t meter;
    bool running, countOnly, noAccent;
    bool roomRunning, independent, fileRunning;
} IBParams;

IBMixer *ib_create(void);
void ib_destroy(IBMixer *m);
void ib_schedule(IBMixer *m, const IBParams *state);
void ib_render(IBMixer *m, int64_t localUs, uint32_t n, float *left, float *right);
// Exactly one background producer. Frame indices are relative to file time zero.
bool ib_has(const IBMixer *m, int64_t asset, int64_t block);
bool ib_store(IBMixer *m, int64_t asset, int64_t block, const float *samples);
uint32_t ib_misses(const IBMixer *m);
typedef struct IBCapture IBCapture;
IBCapture *ib_capture_create(uint32_t capacity);
void ib_capture_destroy(IBCapture *q);
bool ib_capture_push(IBCapture *q, const float *source, uint32_t frames, uint32_t stride);
bool ib_capture_pop(IBCapture *q, float *dest, uint32_t frames);
typedef struct IBInflater IBInflater;
IBInflater *ib_open_inflater(void);
void ib_close_inflater(IBInflater *p);
int ib_inflate(IBInflater *p, const uint8_t *input, uint32_t *inBytes,
               uint8_t *output, uint32_t *outBytes);
uint32_t ib_crc(uint32_t crc, const uint8_t *bytes, uint32_t n);
#endif
