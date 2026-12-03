// What WASAPI and ASIO outputs share: the frame ring fed from Java, play/pause state and the
// counters Java reads for position and dropouts.
//
// Ring frames are canonical: int32 LJ per channel for PCM, or 1 raw DSD byte per channel
// (8 DSD samples, first sample in the MSB) for native DSD.
#pragma once

#include <atomic>
#include <cstdint>
#include <stdexcept>
#include <cwchar>
#include <string>
#include <vector>

#include "ring_buffer.h"
#include "sample_convert.h"

namespace rebit {

class Output {
public:
    virtual ~Output() = default;
    virtual void start() = 0;
    virtual void stop() = 0;  // halts the device; the ring keeps what's queued
    virtual std::wstring describeJson() const = 0;

    void setPaused(bool p) { paused_.store(p); }
    void setEndOfStream(bool e) { eos_.store(e); }

    // Java PCM (interleaved little-endian ints of srcBits_, or DoP when dsd_) into the ring.
    // Blocks while the ring is full. Returns bytes consumed (whole frames), or -1 if closed.
    long long write(const uint8_t* data, size_t len) {
        const size_t srcFrame = (size_t)channels_ * (srcBits_ / 8);
        const size_t frames = len / srcFrame;
        if (frames == 0) return 0;
        eos_.store(false);
        if (dsd_) {
            scratch_.resize(frames * 2 * channels_);
            size_t raw = dopToRaw(data, frames, channels_, scratch_.data());
            if (!ring_.writeAll(scratch_.data(), raw)) return -1;
        } else {
            scratch_.resize(frames * channels_ * 4);
            uint8_t* out = scratch_.data();
            const int step = srcBits_ / 8;
            for (size_t i = 0; i < frames * channels_; ++i) put32(out + i * 4, (uint32_t)readLJ(data + i * step, srcBits_));
            if (!ring_.writeAll(scratch_.data(), frames)) return -1;
        }
        return (long long)(frames * srcFrame);
    }

    bool drain(int timeoutMs) {
        eos_.store(true);
        return ring_.waitEmpty(timeoutMs);
    }

    void flush() { ring_.clear(); }
    void closeRing() { ring_.close(); }

    int64_t framesPlayed() const { return framesPlayed_.load(); }
    int64_t underruns() const { return underruns_.load(); }
    int64_t bufferedFrames() const { return (int64_t)ring_.available(); }
    bool resetRequested() const { return resetRequested_.load(); }

protected:
    // Consumer side: fill `frames` ring frames into dst (already sized), padding with
    // silence when the ring runs dry. A gap counts as a dropout only mid-stream.
    void pull(uint8_t* dst, size_t frames) {
        size_t got = 0;
        if (!paused_.load()) got = ring_.read(dst, frames);
        framesPlayed_.fetch_add((int64_t)got);
        if (got < frames) {
            const size_t fb = ring_.frameBytes();
            if (dsd_) std::memset(dst + got * fb, kDsdSilenceMsb, (frames - got) * fb);
            else std::memset(dst + got * fb, 0, (frames - got) * fb);
            if (running_.load() && !paused_.load() && !eos_.load()) underruns_.fetch_add(1);
        }
    }

    void initRing(int rate, int ringMs) {
        const size_t fb = dsd_ ? (size_t)channels_ : (size_t)channels_ * 4;
        size_t frames = (size_t)((int64_t)rate * ringMs / 1000);
        if (dsd_) frames /= 8;  // a raw DSD frame is 8 samples
        ring_.init(frames < 4096 ? 4096 : frames, fb);
    }

    RingBuffer ring_;
    int channels_ = 2;
    int srcBits_ = 24;
    bool dsd_ = false;
    std::atomic<bool> running_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> eos_{false};
    std::atomic<bool> resetRequested_{false};
    std::atomic<int64_t> framesPlayed_{0};
    std::atomic<int64_t> underruns_{0};

private:
    std::vector<uint8_t> scratch_;
};

// Minimal JSON string escaping for the describe/list payloads.
inline std::wstring jsonStr(const std::wstring& s) {
    std::wstring o = L"\"";
    for (wchar_t c : s) {
        switch (c) {
            case L'"': o += L"\\\""; break;
            case L'\\': o += L"\\\\"; break;
            case L'\n': o += L"\\n"; break;
            case L'\r': o += L"\\r"; break;
            case L'\t': o += L"\\t"; break;
            default:
                if (c < 0x20) { wchar_t b[8]; swprintf(b, 8, L"\\u%04x", (unsigned)c); o += b; }
                else o += c;
        }
    }
    return o + L"\"";
}

}  // namespace rebit
