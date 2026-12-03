// Single-producer / single-consumer frame ring between the Java playback thread (producer)
// and the device's render thread or ASIO callback (consumer). Lock-free on both sides; the
// producer may sleep briefly while the ring is full, and the consumer never blocks.
#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <vector>

namespace rebit {

class RingBuffer {
public:
    void init(size_t capacityFrames, size_t frameBytes) {
        buf_.assign(capacityFrames * frameBytes, 0);
        cap_ = capacityFrames;
        fb_ = frameBytes;
        r_.store(0);
        w_.store(0);
        closed_.store(false);
    }

    size_t frameBytes() const { return fb_; }
    size_t capacity() const { return cap_; }
    size_t available() const { return w_.load(std::memory_order_acquire) - r_.load(std::memory_order_acquire); }

    // Producer: copies up to n frames, returns how many fit.
    size_t write(const uint8_t* src, size_t n) {
        size_t wp = w_.load(std::memory_order_relaxed);
        size_t space = cap_ - (wp - r_.load(std::memory_order_acquire));
        size_t f = std::min(n, space);
        copyIn(wp, src, f);
        w_.store(wp + f, std::memory_order_release);
        return f;
    }

    // Producer: writes all n frames, sleeping while the ring is full. False if closed first.
    bool writeAll(const uint8_t* src, size_t n) {
        while (n > 0) {
            if (closed_.load()) return false;
            size_t f = write(src, n);
            src += f * fb_;
            n -= f;
            if (n > 0) {
                std::unique_lock<std::mutex> lock(m_);
                cv_.wait_for(lock, std::chrono::milliseconds(5));
            }
        }
        return true;
    }

    // Consumer: copies up to n frames, returns how many were there.
    size_t read(uint8_t* dst, size_t n) {
        size_t rp = r_.load(std::memory_order_relaxed);
        size_t f = std::min(n, w_.load(std::memory_order_acquire) - rp);
        copyOut(rp, dst, f);
        r_.store(rp + f, std::memory_order_release);
        if (f) cv_.notify_one();
        return f;
    }

    // Drops everything queued. Only while the consumer is stopped (seek / stop).
    void clear() { r_.store(w_.load()); cv_.notify_all(); }

    // Producer: sleep until the consumer has emptied the ring, or the timeout passes.
    bool waitEmpty(int timeoutMs) {
        auto end = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs);
        while (available() > 0) {
            if (closed_.load() || std::chrono::steady_clock::now() > end) return available() == 0;
            std::unique_lock<std::mutex> lock(m_);
            cv_.wait_for(lock, std::chrono::milliseconds(5));
        }
        return true;
    }

    void close() { closed_.store(true); cv_.notify_all(); }
    bool closed() const { return closed_.load(); }

private:
    void copyIn(size_t pos, const uint8_t* src, size_t frames) {
        size_t at = pos % cap_;
        size_t first = std::min(frames, cap_ - at);
        std::memcpy(&buf_[at * fb_], src, first * fb_);
        if (frames > first) std::memcpy(&buf_[0], src + first * fb_, (frames - first) * fb_);
    }
    void copyOut(size_t pos, uint8_t* dst, size_t frames) {
        size_t at = pos % cap_;
        size_t first = std::min(frames, cap_ - at);
        std::memcpy(dst, &buf_[at * fb_], first * fb_);
        if (frames > first) std::memcpy(dst + first * fb_, &buf_[0], (frames - first) * fb_);
    }

    std::vector<uint8_t> buf_;
    size_t cap_ = 0, fb_ = 1;
    std::atomic<size_t> r_{0}, w_{0};
    std::atomic<bool> closed_{false};
    std::mutex m_;
    std::condition_variable cv_;
};

}  // namespace rebit
