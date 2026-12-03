// Sample conversion for Re:Bit desktop output. Every PCM path goes through one canonical
// form, int32 left-justified ("LJ"), which holds 16-, 24- and 32-bit samples exactly, so
// widening a 16-bit sample to a 24-in-32 container and back is lossless (bit-perfect).
#pragma once

#include <cstdint>
#include <cstring>

namespace rebit {

// How a device wants each sample laid out in memory (all little-endian).
enum class DevFmt {
    I16,      // 16-bit
    I24P,     // 24-bit packed in 3 bytes
    I24in32,  // 24 valid bits, left-justified in 32 (WASAPI "24 in 32")
    I32,      // 32-bit
    I32R16,   // ASIO Int32LSB16: 16 bits right-justified in 32
    I32R18,   // ASIO Int32LSB18
    I32R20,   // ASIO Int32LSB20
    I32R24,   // ASIO Int32LSB24: 24 bits right-justified in 32
    F32,      // IEEE float, -1..1
    F64,      // IEEE double, -1..1
};

inline int devBytes(DevFmt f) {
    switch (f) {
        case DevFmt::I16: return 2;
        case DevFmt::I24P: return 3;
        case DevFmt::F64: return 8;
        default: return 4;
    }
}

// Valid bits a device format carries; a source deeper than this would be truncated.
inline int devValidBits(DevFmt f) {
    switch (f) {
        case DevFmt::I16: case DevFmt::I32R16: return 16;
        case DevFmt::I32R18: return 18;
        case DevFmt::I32R20: return 20;
        case DevFmt::I24P: case DevFmt::I24in32: case DevFmt::I32R24: return 24;
        case DevFmt::F32: return 24;  // float32 holds 24-bit integers exactly
        default: return 32;
    }
}

// One little-endian integer sample of srcBits (16, 24 packed, 32) to int32 LJ.
inline int32_t readLJ(const uint8_t* p, int srcBits) {
    switch (srcBits) {
        case 16: return (int32_t)(((uint32_t)p[0] << 16) | ((uint32_t)p[1] << 24));
        case 24: return (int32_t)(((uint32_t)p[0] << 8) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 24));
        default: return (int32_t)((uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24));
    }
}

inline void put32(uint8_t* out, uint32_t v) {
    out[0] = (uint8_t)v; out[1] = (uint8_t)(v >> 8); out[2] = (uint8_t)(v >> 16); out[3] = (uint8_t)(v >> 24);
}

// One int32 LJ sample in a device's layout. Right shifts are arithmetic, so negative
// samples keep their sign in the right-justified ASIO formats.
inline void writeDev(uint8_t* out, int32_t v, DevFmt f) {
    switch (f) {
        case DevFmt::I16: { uint32_t u = (uint32_t)v >> 16; out[0] = (uint8_t)u; out[1] = (uint8_t)(u >> 8); break; }
        case DevFmt::I24P: { uint32_t u = (uint32_t)v; out[0] = (uint8_t)(u >> 8); out[1] = (uint8_t)(u >> 16); out[2] = (uint8_t)(u >> 24); break; }
        case DevFmt::I24in32: put32(out, (uint32_t)v & 0xFFFFFF00u); break;
        case DevFmt::I32: put32(out, (uint32_t)v); break;
        case DevFmt::I32R16: put32(out, (uint32_t)(v >> 16)); break;
        case DevFmt::I32R18: put32(out, (uint32_t)(v >> 14)); break;
        case DevFmt::I32R20: put32(out, (uint32_t)(v >> 12)); break;
        case DevFmt::I32R24: put32(out, (uint32_t)(v >> 8)); break;
        case DevFmt::F32: { float x = (float)((double)v / 2147483648.0); std::memcpy(out, &x, 4); break; }
        case DevFmt::F64: { double x = (double)v / 2147483648.0; std::memcpy(out, &x, 8); break; }
    }
}

// DSD idle pattern (silence) with the first sample in the most significant bit.
constexpr uint8_t kDsdSilenceMsb = 0x69;

inline uint8_t reverseBits(uint8_t b) {
    b = (uint8_t)((b & 0xF0) >> 4 | (b & 0x0F) << 4);
    b = (uint8_t)((b & 0xCC) >> 2 | (b & 0x33) << 2);
    b = (uint8_t)((b & 0xAA) >> 1 | (b & 0x55) << 1);
    return b;
}

// DoP (DSD over PCM) to raw DSD bytes. Each 24-bit DoP sample (packed little-endian:
// byte 0 = later DSD byte, byte 1 = earlier DSD byte, byte 2 = 0x05/0xFA marker) carries
// 16 DSD bits per channel, most significant bit first in time. Writes 2 raw frames
// (1 byte per channel each) per DoP frame; returns the number of raw frames written.
inline size_t dopToRaw(const uint8_t* dop, size_t dopFrames, int channels, uint8_t* raw) {
    for (size_t f = 0; f < dopFrames; ++f) {
        for (int c = 0; c < channels; ++c) {
            const uint8_t* s = dop + (f * channels + c) * 3;
            raw[(2 * f) * channels + c] = s[1];
            raw[(2 * f + 1) * channels + c] = s[0];
        }
    }
    return dopFrames * 2;
}

}  // namespace rebit
