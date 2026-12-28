#include "../../Support/BandKit.h"
#include <zlib.h>
#include <stdlib.h>

struct IBInflater { z_stream z; };
IBInflater *ib_open_inflater(void) {
    IBInflater *p = calloc(1, sizeof *p);
    if (p && inflateInit2(&p->z, -MAX_WBITS) != Z_OK) { free(p); p = NULL; }
    return p;
}
void ib_close_inflater(IBInflater *p) {
    if (!p) return;
    inflateEnd(&p->z);
    free(p);
}
int ib_inflate(IBInflater *p, const uint8_t *input, uint32_t *inBytes,
               uint8_t *output, uint32_t *outBytes) {
    p->z.next_in = (Bytef *)input;
    p->z.avail_in = *inBytes;
    p->z.next_out = output;
    p->z.avail_out = *outBytes;
    int status = inflate(&p->z, Z_NO_FLUSH);
    *inBytes -= p->z.avail_in;
    *outBytes -= p->z.avail_out;
    p->z.next_in = NULL;
    p->z.next_out = NULL;
    if (status == Z_STREAM_END) return 1;
    if (status == Z_OK && (*inBytes || *outBytes)) return 0;
    return -1;
}
uint32_t ib_crc(uint32_t crc, const uint8_t *bytes, uint32_t n) {
    return (uint32_t)crc32(crc, bytes, n);
}
