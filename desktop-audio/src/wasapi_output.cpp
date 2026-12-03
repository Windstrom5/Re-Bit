// WASAPI output. Exclusive mode hands the DAC the file's own rate and depth untouched; shared
// mode goes through the Windows mixer at its mix format.

#include "wasapi_output.h"

#include <windows.h>
#include <audioclient.h>
#include <avrt.h>
#include <ksmedia.h>
#include <mmdeviceapi.h>
// After the others: initguid makes this header define PKEY_Device_FriendlyName here.
#include <initguid.h>
#include <functiondiscoverykeys_devpkey.h>

#include <cstdio>
#include <thread>
#include <vector>

#include "com_util.h"

namespace rebit {

namespace {

const int kProbeRates[] = {44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000};

struct Candidate { int container; int valid; DevFmt fmt; };

WAVEFORMATEXTENSIBLE makeWfx(int rate, int channels, int container, int valid, bool isFloat) {
    WAVEFORMATEXTENSIBLE w{};
    w.Format.wFormatTag = WAVE_FORMAT_EXTENSIBLE;
    w.Format.nChannels = (WORD)channels;
    w.Format.nSamplesPerSec = (DWORD)rate;
    w.Format.wBitsPerSample = (WORD)container;
    w.Format.nBlockAlign = (WORD)(channels * container / 8);
    w.Format.nAvgBytesPerSec = (DWORD)rate * w.Format.nBlockAlign;
    w.Format.cbSize = sizeof(WAVEFORMATEXTENSIBLE) - sizeof(WAVEFORMATEX);
    w.Samples.wValidBitsPerSample = (WORD)valid;
    w.dwChannelMask = channels == 1 ? SPEAKER_FRONT_CENTER
                    : channels == 2 ? (SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT)
                    : (DWORD)((1u << channels) - 1);
    w.SubFormat = isFloat ? KSDATAFORMAT_SUBTYPE_IEEE_FLOAT : KSDATAFORMAT_SUBTYPE_PCM;
    return w;
}

// Device containers that carry a source depth without losing a bit, best first.
std::vector<Candidate> candidatesFor(int srcBits) {
    if (srcBits <= 16) return {{16, 16, DevFmt::I16}, {32, 24, DevFmt::I24in32}, {24, 24, DevFmt::I24P}, {32, 32, DevFmt::I32}};
    if (srcBits <= 24) return {{32, 24, DevFmt::I24in32}, {24, 24, DevFmt::I24P}, {32, 32, DevFmt::I32}};
    return {{32, 32, DevFmt::I32}};
}

ComPtr<IMMDevice> findDevice(IMMDeviceEnumerator* en, const std::wstring& id) {
    ComPtr<IMMDevice> dev;
    if (id.empty()) check(en->GetDefaultAudioEndpoint(eRender, eConsole, dev.put()), "No default output device");
    else check(en->GetDevice(id.c_str(), dev.put()), "Output device not found (unplugged?)");
    return dev;
}

ComPtr<IAudioClient> activate(IMMDevice* dev) {
    ComPtr<IAudioClient> client;
    check(dev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, (void**)client.put()), "Can't open the device");
    return client;
}

bool isFloatFormat(const WAVEFORMATEX* f) {
    if (f->wFormatTag == WAVE_FORMAT_IEEE_FLOAT) return true;
    if (f->wFormatTag == WAVE_FORMAT_EXTENSIBLE)
        return ((const WAVEFORMATEXTENSIBLE*)f)->SubFormat == KSDATAFORMAT_SUBTYPE_IEEE_FLOAT;
    return false;
}

class WasapiOutput : public Output {
public:
    ~WasapiOutput() override {
        stop();
        closeRing();
        if (event_) CloseHandle(event_);
    }

    void open(const std::wstring& id, bool exclusive, int rate, int srcBits, int channels, int bufferMs) {
        channels_ = channels;
        srcBits_ = srcBits;
        exclusive_ = exclusive;
        ComPtr<IMMDeviceEnumerator> en;
        check(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), (void**)en.put()),
              "Windows audio is unavailable");
        dev_ = findDevice(en.get(), id);
        name_ = deviceName(dev_.get());
        client_ = activate(dev_.get());

        WAVEFORMATEXTENSIBLE wfx{};
        if (exclusive) {
            bool found = false;
            for (const auto& c : candidatesFor(srcBits)) {
                wfx = makeWfx(rate, channels, c.container, c.valid, false);
                if (client_->IsFormatSupported(AUDCLNT_SHAREMODE_EXCLUSIVE, (WAVEFORMATEX*)&wfx, nullptr) == S_OK) {
                    devFmt_ = c.fmt;
                    devChannels_ = channels;
                    found = true;
                    break;
                }
            }
            if (!found) {
                char msg[160];
                snprintf(msg, sizeof msg, "FORMAT: the DAC doesn't take %d-bit / %d Hz in exclusive mode", srcBits, rate);
                throw std::runtime_error(msg);
            }
            deviceRate_ = rate;
            initExclusive(wfx, bufferMs);
        } else {
            WAVEFORMATEX* mix = nullptr;
            check(client_->GetMixFormat(&mix), "Can't read the shared-mode format");
            deviceRate_ = (int)mix->nSamplesPerSec;
            devChannels_ = mix->nChannels;
            const bool isFloat = isFloatFormat(mix);
            const int bits = mix->wBitsPerSample;
            devFmt_ = isFloat ? (bits == 64 ? DevFmt::F64 : DevFmt::F32) : bits == 16 ? DevFmt::I16 : bits == 24 ? DevFmt::I24P : DevFmt::I32;
            if (rate != deviceRate_) {
                CoTaskMemFree(mix);
                char msg[120];
                snprintf(msg, sizeof msg, "SHARED_RATE:%d", deviceRate_);
                throw std::runtime_error(msg);
            }
            HRESULT hr = client_->Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                                             (REFERENCE_TIME)bufferMs * 10000, 0, mix, nullptr);
            CoTaskMemFree(mix);
            check(hr, "Can't open the device in shared mode");
        }
        event_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        check(client_->SetEventHandle(event_), "Can't set up the device event");
        UINT32 frames = 0;
        check(client_->GetBufferSize(&frames), "Can't read the device buffer size");
        bufferFrames_ = frames;
        check(client_->GetService(__uuidof(IAudioRenderClient), (void**)render_.put()), "Can't get the render client");
        REFERENCE_TIME latency = 0;
        client_->GetStreamLatency(&latency);
        latencyMs_ = exclusive ? 1000.0 * frames / deviceRate_ : latency / 10000.0;
        initRing(deviceRate_, 500);
        tmp_.resize((size_t)frames * channels_ * 4);
        // Exclusive mode wants the buffer filled once before Start.
        BYTE* data = nullptr;
        if (SUCCEEDED(render_->GetBuffer(frames, &data))) render_->ReleaseBuffer(frames, AUDCLNT_BUFFERFLAGS_SILENT);
    }

    void start() override {
        if (running_.load()) return;
        running_.store(true);
        thread_ = std::thread([this] { renderLoop(); });
        check(client_->Start(), "The device refused to start");
    }

    void stop() override {
        if (!running_.exchange(false)) return;
        if (event_) SetEvent(event_);
        if (thread_.joinable()) thread_.join();
        if (client_) {
            client_->Stop();
            client_->Reset();
        }
    }

    std::wstring describeJson() const override {
        wchar_t b[512];
        swprintf(b, 512,
                 L"{\"api\":\"WASAPI\",\"mode\":\"%s\",\"device\":%s,\"rate\":%d,\"channels\":%d,\"deviceBits\":%d,"
                 L"\"container\":%d,\"float\":%s,\"bufferFrames\":%u,\"latencyMs\":%.2f}",
                 exclusive_ ? L"exclusive" : L"shared", jsonStr(name_).c_str(), deviceRate_, devChannels_,
                 devValidBits(devFmt_), devBytes(devFmt_) * 8,
                 (devFmt_ == DevFmt::F32 || devFmt_ == DevFmt::F64) ? L"true" : L"false", bufferFrames_, latencyMs_);
        return b;
    }

private:
    void initExclusive(WAVEFORMATEXTENSIBLE& wfx, int bufferMs) {
        REFERENCE_TIME def = 0, minPeriod = 0;
        client_->GetDevicePeriod(&def, &minPeriod);
        REFERENCE_TIME period = (REFERENCE_TIME)bufferMs * 10000;
        if (period < minPeriod) period = minPeriod;
        HRESULT hr = client_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, period, period,
                                         (WAVEFORMATEX*)&wfx, nullptr);
        if (hr == AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED) {
            // The driver wants a period that is a whole number of its own frames: ask it which.
            UINT32 frames = 0;
            client_->GetBufferSize(&frames);
            period = (REFERENCE_TIME)(10000.0 * 1000 * frames / wfx.Format.nSamplesPerSec + 0.5);
            client_ = activate(dev_.get());
            hr = client_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, period, period,
                                     (WAVEFORMATEX*)&wfx, nullptr);
        }
        check(hr, "Can't open the device in exclusive mode");
    }

    void renderLoop() {
        ComScope com(false);
        DWORD task = 0;
        HANDLE mmcss = AvSetMmThreadCharacteristicsW(L"Pro Audio", &task);
        const int db = devBytes(devFmt_);
        while (running_.load()) {
            if (WaitForSingleObject(event_, 2000) != WAIT_OBJECT_0) continue;
            if (!running_.load()) break;
            UINT32 frames = bufferFrames_;
            if (!exclusive_) {
                UINT32 padding = 0;
                if (FAILED(client_->GetCurrentPadding(&padding))) continue;
                frames = bufferFrames_ - padding;
            }
            if (frames == 0) continue;
            BYTE* data = nullptr;
            HRESULT hr = render_->GetBuffer(frames, &data);
            if (FAILED(hr)) {
                if (hr == AUDCLNT_E_DEVICE_INVALIDATED) resetRequested_.store(true);
                continue;
            }
            pull(tmp_.data(), frames);
            const int32_t* src = (const int32_t*)tmp_.data();
            for (UINT32 f = 0; f < frames; ++f) {
                for (int c = 0; c < devChannels_; ++c) {
                    int32_t v = 0;
                    if (c < channels_) v = src[f * channels_ + c];
                    else if (channels_ == 1 && c == 1) v = src[f];
                    writeDev(data + ((size_t)f * devChannels_ + c) * db, v, devFmt_);
                }
            }
            render_->ReleaseBuffer(frames, 0);
        }
        if (mmcss) AvRevertMmThreadCharacteristics(mmcss);
    }

public:
    static std::wstring deviceName(IMMDevice* dev) {
        ComPtr<IPropertyStore> props;
        std::wstring name = L"Output device";
        if (SUCCEEDED(dev->OpenPropertyStore(STGM_READ, props.put()))) {
            PROPVARIANT v;
            PropVariantInit(&v);
            if (SUCCEEDED(props->GetValue(PKEY_Device_FriendlyName, &v)) && v.vt == VT_LPWSTR) name = v.pwszVal;
            PropVariantClear(&v);
        }
        return name;
    }

private:
    ComPtr<IMMDevice> dev_;
    ComPtr<IAudioClient> client_;
    ComPtr<IAudioRenderClient> render_;
    HANDLE event_ = nullptr;
    std::thread thread_;
    std::wstring name_;
    bool exclusive_ = true;
    DevFmt devFmt_ = DevFmt::I32;
    int devChannels_ = 2;
    int deviceRate_ = 44100;
    UINT32 bufferFrames_ = 0;
    double latencyMs_ = 0;
    std::vector<uint8_t> tmp_;
};

}  // namespace

std::wstring wasapiListJson() {
    ComPtr<IMMDeviceEnumerator> en;
    check(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), (void**)en.put()),
          "Windows audio is unavailable");
    std::wstring defaultId;
    {
        ComPtr<IMMDevice> def;
        if (SUCCEEDED(en->GetDefaultAudioEndpoint(eRender, eConsole, def.put()))) {
            LPWSTR id = nullptr;
            if (SUCCEEDED(def->GetId(&id))) { defaultId = id; CoTaskMemFree(id); }
        }
    }
    ComPtr<IMMDeviceCollection> all;
    check(en->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, all.put()), "Can't list output devices");
    UINT count = 0;
    all->GetCount(&count);
    std::wstring out = L"[";
    for (UINT i = 0; i < count; ++i) {
        ComPtr<IMMDevice> dev;
        if (FAILED(all->Item(i, dev.put()))) continue;
        LPWSTR idRaw = nullptr;
        if (FAILED(dev->GetId(&idRaw))) continue;
        std::wstring id = idRaw;
        CoTaskMemFree(idRaw);
        ComPtr<IAudioClient> client;
        if (FAILED(dev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, (void**)client.put()))) continue;
        int mixRate = 0, mixChannels = 0, mixBits = 0;
        WAVEFORMATEX* mix = nullptr;
        if (SUCCEEDED(client->GetMixFormat(&mix))) {
            mixRate = (int)mix->nSamplesPerSec;
            mixChannels = mix->nChannels;
            mixBits = mix->wBitsPerSample;
            CoTaskMemFree(mix);
        }
        int probeChannels = mixChannels >= 2 ? 2 : (mixChannels > 0 ? mixChannels : 2);
        std::wstring excl = L"[";
        bool firstRate = true;
        for (int rate : kProbeRates) {
            std::wstring bits;
            const Candidate probes[] = {{16, 16, DevFmt::I16}, {24, 24, DevFmt::I24P}, {32, 24, DevFmt::I24in32}, {32, 32, DevFmt::I32}};
            bool has16 = false, has24 = false, has32 = false;
            for (const auto& c : probes) {
                auto wfx = makeWfx(rate, probeChannels, c.container, c.valid, false);
                if (client->IsFormatSupported(AUDCLNT_SHAREMODE_EXCLUSIVE, (WAVEFORMATEX*)&wfx, nullptr) == S_OK) {
                    if (c.valid == 16) has16 = true;
                    else if (c.valid == 24) has24 = true;
                    else has32 = true;
                }
            }
            if (has16) bits += L"16,";
            if (has24) bits += L"24,";
            if (has32) bits += L"32,";
            if (bits.empty()) continue;
            bits.pop_back();
            wchar_t b[96];
            swprintf(b, 96, L"%s{\"rate\":%d,\"bits\":[%s]}", firstRate ? L"" : L",", rate, bits.c_str());
            excl += b;
            firstRate = false;
        }
        excl += L"]";
        wchar_t nums[160];
        swprintf(nums, 160, L",\"mixRate\":%d,\"mixChannels\":%d,\"mixBits\":%d,\"default\":%s,\"exclusive\":", mixRate,
                 mixChannels, mixBits, id == defaultId ? L"true" : L"false");
        if (out.size() > 1) out += L",";
        out += L"{\"id\":" + jsonStr(id) + L",\"name\":" + jsonStr(WasapiOutput::deviceName(dev.get())) + nums + excl + L"}";
    }
    return out + L"]";
}

Output* openWasapi(const std::wstring& deviceId, bool exclusive, int rate, int srcBits, int channels, int bufferMs) {
    auto* out = new WasapiOutput();
    try {
        out->open(deviceId, exclusive, rate, srcBits, channels, bufferMs);
    } catch (...) {
        delete out;
        throw;
    }
    return out;
}

}  // namespace rebit
