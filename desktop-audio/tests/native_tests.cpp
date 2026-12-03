// Native unit tests: sample conversion is bit-exact both ways, DoP unpacks to the right raw
// DSD bytes, and the ring keeps frames in order across wrap-around and producer waits.
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <vector>

#include "ring_buffer.h"
#include "sample_convert.h"

using namespace rebit;

static int failures = 0;
#define EXPECT(cond)                                                     \
    do {                                                                 \
        if (!(cond)) {                                                   \
            std::printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #cond); \
            ++failures;                                                  \
        }                                                                \
    } while (0)

static int32_t le16(const uint8_t* p) { return (int16_t)(p[0] | (p[1] << 8)); }
static int32_t le24(const uint8_t* p) { return ((int32_t)((uint32_t)p[0] << 8 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 24)) >> 8; }
static int32_t le32(const uint8_t* p) { return (int32_t)((uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24); }

static void bitExact16() {
    for (int v = -32768; v <= 32767; v += 7) {
        uint8_t src[2] = {(uint8_t)v, (uint8_t)(v >> 8)};
        int32_t lj = readLJ(src, 16);
        uint8_t o[8];
        writeDev(o, lj, DevFmt::I16);      EXPECT(le16(o) == v);
        writeDev(o, lj, DevFmt::I24in32);  EXPECT(le32(o) == v * 65536);
        writeDev(o, lj, DevFmt::I24P);     EXPECT(le24(o) == v * 256);
        writeDev(o, lj, DevFmt::I32R16);   EXPECT(le32(o) == v);
        writeDev(o, lj, DevFmt::I32R24);   EXPECT(le32(o) == v * 256);
    }
}

static void bitExact24() {
    const int32_t vals[] = {-8388608, -8388607, -1, 0, 1, 12345, -654321, 8388607};
    for (int32_t v : vals) {
        uint8_t src[3] = {(uint8_t)v, (uint8_t)(v >> 8), (uint8_t)(v >> 16)};
        int32_t lj = readLJ(src, 24);
        EXPECT(lj == v * 256);
        uint8_t o[8];
        writeDev(o, lj, DevFmt::I24P);    EXPECT(le24(o) == v);
        writeDev(o, lj, DevFmt::I24in32); EXPECT(le32(o) == v * 256);
        writeDev(o, lj, DevFmt::I32R24);  EXPECT(le32(o) == v);
        writeDev(o, lj, DevFmt::I32);     EXPECT(le32(o) == v * 256);
        writeDev(o, lj, DevFmt::F32);
        float f;
        std::memcpy(&f, o, 4);
        EXPECT((int32_t)(f * 8388608.0f) == v);  // float32 holds every 24-bit value exactly
    }
}

static void bitExact32() {
    const int32_t vals[] = {INT32_MIN, -1, 0, 1, 0x12345678, INT32_MAX};
    for (int32_t v : vals) {
        uint8_t src[4] = {(uint8_t)v, (uint8_t)(v >> 8), (uint8_t)(v >> 16), (uint8_t)(v >> 24)};
        EXPECT(readLJ(src, 32) == v);
        uint8_t o[4];
        writeDev(o, readLJ(src, 32), DevFmt::I32);
        EXPECT(le32(o) == v);
    }
}

static void dop() {
    // Two DoP stereo frames: L = DSD bytes 0xA1 0xB2, then 0xC3 0xD4; R = 0x11 0x22, 0x33 0x44.
    const uint8_t in[] = {
        0xB2, 0xA1, 0x05, 0x22, 0x11, 0x05,
        0xD4, 0xC3, 0xFA, 0x44, 0x33, 0xFA,
    };
    uint8_t raw[8];
    EXPECT(dopToRaw(in, 2, 2, raw) == 4);
    const uint8_t want[] = {0xA1, 0x11, 0xB2, 0x22, 0xC3, 0x33, 0xD4, 0x44};
    for (int i = 0; i < 8; ++i) EXPECT(raw[i] == want[i]);
    EXPECT(reverseBits(0x01) == 0x80);
    EXPECT(reverseBits(kDsdSilenceMsb) == 0x96);
}

static void ring() {
    RingBuffer r;
    r.init(100, 4);
    std::vector<uint8_t> a(4 * 70), b(4 * 70);
    for (size_t i = 0; i < a.size(); ++i) a[i] = (uint8_t)i;
    EXPECT(r.write(a.data(), 70) == 70);
    EXPECT(r.write(a.data(), 70) == 30);  // full at 100
    EXPECT(r.read(b.data(), 60) == 60);
    for (size_t i = 0; i < 240; ++i) EXPECT(b[i] == a[i]);

    // Producer/consumer across threads: 200k frames through a 1000-frame ring, in order.
    RingBuffer q;
    q.init(1000, 4);
    const uint32_t total = 200000;
    std::thread producer([&] {
        std::vector<uint8_t> chunk(4 * 333);
        uint32_t next = 0;
        while (next < total) {
            uint32_t n = std::min<uint32_t>(333, total - next);
            for (uint32_t i = 0; i < n; ++i) put32(&chunk[i * 4], next + i);
            q.writeAll(chunk.data(), n);
            next += n;
        }
    });
    uint32_t expect = 0;
    std::vector<uint8_t> out(4 * 257);
    while (expect < total) {
        size_t got = q.read(out.data(), 257);
        for (size_t i = 0; i < got; ++i) {
            uint32_t v = (uint32_t)le32(&out[i * 4]);
            if (v != expect) { EXPECT(v == expect); expect = total; break; }
            ++expect;
        }
        if (got == 0) std::this_thread::yield();
    }
    producer.join();
}

int main() {
    bitExact16();
    bitExact24();
    bitExact32();
    dop();
    ring();
    if (failures) {
        std::printf("%d native test failure(s)\n", failures);
        return 1;
    }
    std::printf("native tests passed\n");
    return 0;
}
