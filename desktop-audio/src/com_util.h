// Small COM helpers: an owning pointer, HRESULT-to-exception, and per-thread COM setup.
#pragma once

#include <windows.h>
#include <objbase.h>

#include <cstdio>
#include <stdexcept>
#include <string>

namespace rebit {

template <typename T>
class ComPtr {
public:
    ComPtr() = default;
    ComPtr(const ComPtr&) = delete;
    ComPtr& operator=(const ComPtr&) = delete;
    ComPtr(ComPtr&& o) noexcept : p_(o.p_) { o.p_ = nullptr; }
    ComPtr& operator=(ComPtr&& o) noexcept {
        if (this != &o) { reset(); p_ = o.p_; o.p_ = nullptr; }
        return *this;
    }
    ~ComPtr() { reset(); }
    T* get() const { return p_; }
    T* operator->() const { return p_; }
    T** put() { reset(); return &p_; }
    explicit operator bool() const { return p_ != nullptr; }
    void reset() { if (p_) { p_->Release(); p_ = nullptr; } }

private:
    T* p_ = nullptr;
};

inline std::string hrText(HRESULT hr) {
    switch ((unsigned long)hr) {
        case 0x8889000AUL: return "the device is in use by another app in exclusive mode";
        case 0x88890008UL: return "the format isn't supported";
        case 0x88890004UL: return "the device was unplugged or disabled";
        case 0x8889000EUL: return "exclusive mode is not allowed for this device (Sound settings > Advanced)";
        case 0x88890019UL: return "the buffer size isn't aligned for this device";
        case 0x80070005UL: return "access denied";
        case 0xC00D36C4UL: return "this file type isn't supported by Windows";
        case 0xC00D36B4UL: return "the file's format isn't supported";
    }
    char b[32];
    snprintf(b, sizeof b, "0x%08lX", (unsigned long)hr);
    return b;
}

inline void check(HRESULT hr, const char* what) {
    if (FAILED(hr)) throw std::runtime_error(std::string(what) + ": " + hrText(hr));
}

// COM for the calling thread, set up once and kept for the thread's life (JVM threads
// outlive any one call). The first call on a thread picks the apartment: the audio control
// thread asks for STA (ASIO drivers expect it), render / decode threads take MTA.
class ComScope {
public:
    explicit ComScope(bool sta) {
        thread_local bool ready = false;
        if (ready) return;
        HRESULT hr = CoInitializeEx(nullptr, sta ? COINIT_APARTMENTTHREADED : COINIT_MULTITHREADED);
        ready = SUCCEEDED(hr) || hr == RPC_E_CHANGED_MODE;
    }
};

}  // namespace rebit
