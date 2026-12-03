// ASIO output through Steinberg's ASIO SDK (host/asiodrivers + common/asio). The driver
// pulls audio through bufferSwitch; we deinterleave from the ring into its channel buffers
// in whatever sample type the driver uses. ASIO never mixes or resamples, so PCM at the
// file's rate and DSD in the driver's DSD mode both reach the DAC unchanged.

#include "asio_output.h"

#include <windows.h>

#include <cstdio>
#include <mutex>
#include <vector>

#include "asiosys.h"
#include "asio.h"
#include "asiodrivers.h"

extern AsioDrivers* asioDrivers;
bool loadAsioDriver(char* name);

namespace rebit {

namespace {

std::wstring widen(const std::string& s) {
    int n = MultiByteToWideChar(CP_ACP, 0, s.c_str(), -1, nullptr, 0);
    std::wstring w(n > 0 ? n - 1 : 0, L'\0');
    if (n > 1) MultiByteToWideChar(CP_ACP, 0, s.c_str(), -1, &w[0], n);
    return w;
}

bool pcmType(ASIOSampleType t, DevFmt& out) {
    switch (t) {
        case ASIOSTInt16LSB: out = DevFmt::I16; return true;
        case ASIOSTInt24LSB: out = DevFmt::I24P; return true;
        case ASIOSTInt32LSB: out = DevFmt::I32; return true;
        case ASIOSTInt32LSB16: out = DevFmt::I32R16; return true;
        case ASIOSTInt32LSB18: out = DevFmt::I32R18; return true;
        case ASIOSTInt32LSB20: out = DevFmt::I32R20; return true;
        case ASIOSTInt32LSB24: out = DevFmt::I32R24; return true;
        case ASIOSTFloat32LSB: out = DevFmt::F32; return true;
        case ASIOSTFloat64LSB: out = DevFmt::F64; return true;
        default: return false;
    }
}

const wchar_t* typeName(ASIOSampleType t) {
    switch (t) {
        case ASIOSTInt16LSB: return L"Int16LSB";
        case ASIOSTInt24LSB: return L"Int24LSB";
        case ASIOSTInt32LSB: return L"Int32LSB";
        case ASIOSTInt32LSB16: return L"Int32LSB16";
        case ASIOSTInt32LSB18: return L"Int32LSB18";
        case ASIOSTInt32LSB20: return L"Int32LSB20";
        case ASIOSTInt32LSB24: return L"Int32LSB24";
        case ASIOSTFloat32LSB: return L"Float32LSB";
        case ASIOSTFloat64LSB: return L"Float64LSB";
        case ASIOSTDSDInt8LSB1: return L"DSDInt8LSB1";
        case ASIOSTDSDInt8MSB1: return L"DSDInt8MSB1";
        case ASIOSTDSDInt8NER8: return L"DSDInt8NER8";
        default: return L"unknown";
    }
}

class AsioOutput;
AsioOutput* gActive = nullptr;  // the ASIO callbacks carry no context pointer
std::mutex gLock;

class AsioOutput : public Output {
public:
    ~AsioOutput() override {
        stop();
        closeRing();
        if (buffersCreated_) ASIODisposeBuffers();
        if (initialised_) ASIOExit();
        if (asioDrivers) asioDrivers->removeCurrentDriver();
        std::lock_guard<std::mutex> g(gLock);
        if (gActive == this) gActive = nullptr;
    }

    void open(const std::string& driver, int rate, int srcBits, int channels, bool dsd) {
        {
            std::lock_guard<std::mutex> g(gLock);
            if (gActive) throw std::runtime_error("Another ASIO driver is already open");
            gActive = this;
        }
        driver_ = driver;
        channels_ = channels;
        srcBits_ = srcBits;
        dsd_ = dsd;
        std::vector<char> name(driver.begin(), driver.end());
        name.push_back('\0');
        if (!loadAsioDriver(name.data())) throw std::runtime_error("Can't load the ASIO driver \"" + driver + "\"");
        ASIODriverInfo info{};
        info.asioVersion = 2;
        info.sysRef = GetDesktopWindow();
        if (ASIOInit(&info) != ASE_OK)
            throw std::runtime_error(std::string("The ASIO driver didn't start: ") + info.errorMessage);
        initialised_ = true;

        if (dsd) {
            ASIOIoFormat fmt{};
            fmt.FormatType = kASIODSDFormat;
            if (ASIOFuture(kAsioSetIoFormat, &fmt) != ASE_SUCCESS)
                throw std::runtime_error("NO_DSD: this ASIO driver has no native DSD mode");
        } else {
            // A driver left in DSD mode by another app must be put back to PCM.
            ASIOIoFormat fmt{};
            fmt.FormatType = kASIOPCMFormat;
            ASIOFuture(kAsioSetIoFormat, &fmt);
        }

        if (ASIOCanSampleRate((ASIOSampleRate)rate) != ASE_OK) {
            char msg[128];
            snprintf(msg, sizeof msg, "FORMAT: the ASIO driver doesn't take %d Hz", rate);
            throw std::runtime_error(msg);
        }
        if (ASIOSetSampleRate((ASIOSampleRate)rate) != ASE_OK) throw std::runtime_error("The ASIO driver refused the sample rate");
        rate_ = rate;

        long inputs = 0, outputs = 0;
        ASIOGetChannels(&inputs, &outputs);
        if (outputs < channels) throw std::runtime_error("The ASIO driver has fewer outputs than the track has channels");
        long minSize = 0, maxSize = 0, pref = 0, gran = 0;
        if (ASIOGetBufferSize(&minSize, &maxSize, &pref, &gran) != ASE_OK) throw std::runtime_error("The ASIO driver gave no buffer size");
        bufferSize_ = pref;

        infos_.assign(channels, ASIOBufferInfo{});
        for (int c = 0; c < channels; ++c) {
            infos_[c].isInput = ASIOFalse;
            infos_[c].channelNum = c;
        }
        callbacks_.bufferSwitch = &AsioOutput::onBufferSwitch;
        callbacks_.sampleRateDidChange = &AsioOutput::onRateChange;
        callbacks_.asioMessage = &AsioOutput::onMessage;
        callbacks_.bufferSwitchTimeInfo = &AsioOutput::onBufferSwitchTimeInfo;
        if (ASIOCreateBuffers(infos_.data(), channels, bufferSize_, &callbacks_) != ASE_OK)
            throw std::runtime_error("The ASIO driver couldn't create its buffers");
        buffersCreated_ = true;

        ASIOChannelInfo ci{};
        ci.channel = 0;
        ci.isInput = ASIOFalse;
        if (ASIOGetChannelInfo(&ci) != ASE_OK) throw std::runtime_error("The ASIO driver gave no channel info");
        sampleType_ = ci.type;
        if (dsd) {
            if (sampleType_ != ASIOSTDSDInt8MSB1 && sampleType_ != ASIOSTDSDInt8LSB1)
                throw std::runtime_error("NO_DSD: the driver's DSD sample type isn't supported");
        } else if (!pcmType(sampleType_, devFmt_)) {
            throw std::runtime_error("The ASIO driver uses an unsupported sample type");
        }
        long inLat = 0, outLat = 0;
        if (ASIOGetLatencies(&inLat, &outLat) == ASE_OK) outLatency_ = outLat;
        postOutput_ = ASIOOutputReady() == ASE_OK;
        initRing(rate, 500);
        tmp_.resize((size_t)bufferSize_ * channels_ * (dsd ? 1 : 4));
    }

    void start() override {
        if (running_.exchange(true)) return;
        if (ASIOStart() != ASE_OK) {
            running_.store(false);
            throw std::runtime_error("The ASIO driver refused to start");
        }
    }

    void stop() override {
        if (!running_.exchange(false)) return;
        ASIOStop();
    }

    std::wstring describeJson() const override {
        wchar_t b[512];
        const double latencyMs = rate_ > 0 ? 1000.0 * (bufferSize_ + outLatency_) / (dsd_ ? rate_ / 8.0 : rate_) : 0;
        swprintf(b, 512,
                 L"{\"api\":\"ASIO\",\"mode\":\"%s\",\"device\":%s,\"rate\":%d,\"channels\":%d,\"deviceBits\":%d,"
                 L"\"sampleType\":\"%s\",\"bufferFrames\":%ld,\"latencyMs\":%.2f}",
                 dsd_ ? L"native-dsd" : L"pcm", jsonStr(widen(driver_)).c_str(), rate_, channels_,
                 dsd_ ? 1 : devValidBits(devFmt_), typeName(sampleType_), bufferSize_, latencyMs);
        return b;
    }

private:
    void fill(long index) {
        // ASIO buffers count samples; a DSD "sample" here is one byte (8 DSD bits).
        pull(tmp_.data(), (size_t)bufferSize_);
        if (dsd_) {
            const bool lsb = sampleType_ == ASIOSTDSDInt8LSB1;
            for (int c = 0; c < channels_; ++c) {
                auto* dst = (uint8_t*)infos_[c].buffers[index];
                for (long i = 0; i < bufferSize_; ++i) {
                    uint8_t b = tmp_[(size_t)i * channels_ + c];
                    dst[i] = lsb ? reverseBits(b) : b;
                }
            }
        } else {
            const int db = devBytes(devFmt_);
            const int32_t* src = (const int32_t*)tmp_.data();
            for (int c = 0; c < channels_; ++c) {
                auto* dst = (uint8_t*)infos_[c].buffers[index];
                for (long i = 0; i < bufferSize_; ++i) writeDev(dst + (size_t)i * db, src[(size_t)i * channels_ + c], devFmt_);
            }
        }
        if (postOutput_) ASIOOutputReady();
    }

    static void onBufferSwitch(long index, ASIOBool) {
        if (gActive) gActive->fill(index);
    }
    static ASIOTime* onBufferSwitchTimeInfo(ASIOTime* params, long index, ASIOBool processNow) {
        onBufferSwitch(index, processNow);
        return params;
    }
    static void onRateChange(ASIOSampleRate) {
        if (gActive) gActive->resetRequested_.store(true);
    }
    static long onMessage(long selector, long value, void*, double*) {
        switch (selector) {
            case kAsioSelectorSupported:
                return value == kAsioResetRequest || value == kAsioEngineVersion || value == kAsioResyncRequest ||
                       value == kAsioLatenciesChanged || value == kAsioSupportsTimeInfo;
            case kAsioEngineVersion: return 2;
            case kAsioResetRequest:
                if (gActive) gActive->resetRequested_.store(true);
                return 1;
            case kAsioResyncRequest: return 1;
            case kAsioLatenciesChanged: return 1;
            case kAsioSupportsTimeInfo: return 0;  // plain bufferSwitch is enough
            default: return 0;
        }
    }

    std::string driver_;
    bool initialised_ = false;
    bool buffersCreated_ = false;
    bool postOutput_ = false;
    int rate_ = 0;
    long bufferSize_ = 0;
    long outLatency_ = 0;
    ASIOSampleType sampleType_ = ASIOSTInt32LSB;
    DevFmt devFmt_ = DevFmt::I32;
    std::vector<ASIOBufferInfo> infos_;
    ASIOCallbacks callbacks_{};
    std::vector<uint8_t> tmp_;
};

}  // namespace

std::wstring asioListJson() {
    if (!asioDrivers) asioDrivers = new AsioDrivers();
    const long kMax = 32;
    std::vector<std::vector<char>> storage(kMax, std::vector<char>(64, '\0'));
    std::vector<char*> names(kMax);
    for (long i = 0; i < kMax; ++i) names[i] = storage[i].data();
    long n = asioDrivers->getDriverNames(names.data(), kMax);
    std::wstring out = L"[";
    for (long i = 0; i < n; ++i) {
        if (i) out += L",";
        out += L"{\"name\":" + jsonStr(widen(names[i])) + L"}";
    }
    return out + L"]";
}

Output* openAsio(const std::string& driver, int rate, int srcBits, int channels, bool dsd) {
    auto* out = new AsioOutput();
    try {
        out->open(driver, rate, srcBits, channels, dsd);
    } catch (...) {
        delete out;
        throw;
    }
    return out;
}

void asioControlPanel(const std::string& driver) {
    {
        std::lock_guard<std::mutex> g(gLock);
        if (gActive) {
            ASIOControlPanel();
            return;
        }
    }
    std::vector<char> name(driver.begin(), driver.end());
    name.push_back('\0');
    if (!loadAsioDriver(name.data())) throw std::runtime_error("Can't load the ASIO driver \"" + driver + "\"");
    ASIODriverInfo info{};
    info.asioVersion = 2;
    info.sysRef = GetDesktopWindow();
    if (ASIOInit(&info) == ASE_OK) {
        ASIOControlPanel();
        ASIOExit();
    }
    asioDrivers->removeCurrentDriver();
}

}  // namespace rebit
