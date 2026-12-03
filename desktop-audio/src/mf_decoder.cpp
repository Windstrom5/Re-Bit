#include "mf_decoder.h"

#include <windows.h>
#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <propkey.h>
#include <propvarutil.h>
#include <shobjidl.h>

#include <cstring>
#include <mutex>

#include "com_util.h"
#include "output.h"

namespace rebit {

namespace {

void ensureMf() {
    static std::once_flag once;
    std::call_once(once, [] { MFStartup(MF_VERSION, MFSTARTUP_LITE); });
}

bool trySetPcm(IMFSourceReader* r, int rate, int channels, int bits) {
    ComPtr<IMFMediaType> t;
    if (FAILED(MFCreateMediaType(t.put()))) return false;
    t->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
    t->SetGUID(MF_MT_SUBTYPE, MFAudioFormat_PCM);
    t->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, (UINT32)bits);
    t->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, (UINT32)rate);
    t->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, (UINT32)channels);
    t->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, (UINT32)(channels * bits / 8));
    t->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, (UINT32)(rate * channels * bits / 8));
    t->SetUINT32(MF_MT_ALL_SAMPLES_INDEPENDENT, TRUE);
    return SUCCEEDED(r->SetCurrentMediaType((DWORD)MF_SOURCE_READER_FIRST_AUDIO_STREAM, nullptr, t.get()));
}

}  // namespace

MfDecoder::~MfDecoder() {
    if (reader_) reader_->Release();
}

void MfDecoder::open(const std::wstring& path) {
    ensureMf();
    check(MFCreateSourceReaderFromURL(path.c_str(), nullptr, &reader_), "Can't open the file");
    reader_->SetStreamSelection((DWORD)MF_SOURCE_READER_ALL_STREAMS, FALSE);
    check(reader_->SetStreamSelection((DWORD)MF_SOURCE_READER_FIRST_AUDIO_STREAM, TRUE), "The file has no audio");

    ComPtr<IMFMediaType> native;
    check(reader_->GetNativeMediaType((DWORD)MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, native.put()), "Can't read the audio format");
    GUID subtype{};
    native->GetGUID(MF_MT_SUBTYPE, &subtype);
    UINT32 r = 0, c = 0, b = 0;
    native->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &r);
    native->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &c);
    native->GetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, &b);
    rate = (int)r;
    channels = (int)c;
    lossless = subtype == MFAudioFormat_FLAC || subtype == MFAudioFormat_ALAC || subtype == MFAudioFormat_PCM;
    // Lossless keeps its own depth (16/24/32) so decoding stays bit-exact; anything else
    // (lossy, or a 20-bit FLAC) is delivered as 24-bit.
    bits = (lossless && (b == 16 || b == 24 || b == 32)) ? (int)b : 24;
    if (!trySetPcm(reader_, rate, channels, bits)) {
        if (bits != 16 && trySetPcm(reader_, rate, channels, 16)) bits = 16;
        else throw std::runtime_error("Windows can't decode this file to PCM");
    }
    PROPVARIANT v;
    PropVariantInit(&v);
    if (SUCCEEDED(reader_->GetPresentationAttribute((DWORD)MF_SOURCE_READER_MEDIASOURCE, MF_PD_DURATION, &v)) && v.vt == VT_UI8)
        durationMs = (int64_t)(v.uhVal.QuadPart / 10000);
    PropVariantClear(&v);
}

int MfDecoder::read(uint8_t* dst, int len) {
    int written = 0;
    while (written < len) {
        if (pendingOff_ < pending_.size()) {
            size_t n = std::min((size_t)(len - written), pending_.size() - pendingOff_);
            std::memcpy(dst + written, pending_.data() + pendingOff_, n);
            pendingOff_ += n;
            written += (int)n;
            continue;
        }
        if (eof_) break;
        DWORD flags = 0;
        LONGLONG ts = 0;
        ComPtr<IMFSample> sample;
        HRESULT hr = reader_->ReadSample((DWORD)MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, nullptr, &flags, &ts, sample.put());
        if (FAILED(hr)) throw std::runtime_error("Decoding failed: " + hrText(hr));
        if (flags & MF_SOURCE_READERF_ENDOFSTREAM) { eof_ = true; }
        if (!sample) continue;
        ComPtr<IMFMediaBuffer> buf;
        if (FAILED(sample->ConvertToContiguousBuffer(buf.put()))) continue;
        BYTE* p = nullptr;
        DWORD size = 0;
        if (SUCCEEDED(buf->Lock(&p, nullptr, &size))) {
            pending_.assign(p, p + size);
            pendingOff_ = 0;
            buf->Unlock();
        }
    }
    return (written == 0 && eof_) ? -1 : written;
}

void MfDecoder::seek(int64_t ms) {
    PROPVARIANT v;
    PropVariantInit(&v);
    v.vt = VT_I8;
    v.hVal.QuadPart = ms * 10000;
    reader_->SetCurrentPosition(GUID_NULL, v);
    PropVariantClear(&v);
    pending_.clear();
    pendingOff_ = 0;
    eof_ = false;
}

std::wstring readTagsJson(const std::wstring& path) {
    ComPtr<IPropertyStore> store;
    if (FAILED(SHGetPropertyStoreFromParsingName(path.c_str(), nullptr, GPS_DEFAULT, __uuidof(IPropertyStore), (void**)store.put())))
        return L"{}";
    std::wstring out = L"{";
    auto addText = [&](const wchar_t* key, REFPROPERTYKEY pk) {
        PROPVARIANT v;
        PropVariantInit(&v);
        if (SUCCEEDED(store->GetValue(pk, &v)) && v.vt != VT_EMPTY) {
            PWSTR s = nullptr;
            if (SUCCEEDED(PropVariantToStringAlloc(v, &s)) && s && *s) {
                if (out.size() > 1) out += L",";
                out += jsonStr(key) + L":" + jsonStr(s);
            }
            CoTaskMemFree(s);
        }
        PropVariantClear(&v);
    };
    auto addNum = [&](const wchar_t* key, REFPROPERTYKEY pk, double scale) {
        PROPVARIANT v;
        PropVariantInit(&v);
        if (SUCCEEDED(store->GetValue(pk, &v)) && v.vt != VT_EMPTY) {
            ULONGLONG n = 0;
            if (SUCCEEDED(PropVariantToUInt64(v, &n)) && n > 0) {
                wchar_t b[64];
                swprintf(b, 64, L"%s\"%s\":%lld", out.size() > 1 ? L"," : L"", key, (long long)(n * scale));
                out += b;
            }
        }
        PropVariantClear(&v);
    };
    addText(L"title", PKEY_Title);
    addText(L"artist", PKEY_Music_Artist);
    addText(L"albumArtist", PKEY_Music_AlbumArtist);
    addText(L"album", PKEY_Music_AlbumTitle);
    addText(L"genre", PKEY_Music_Genre);
    addNum(L"track", PKEY_Music_TrackNumber, 1);
    addNum(L"year", PKEY_Media_Year, 1);
    addNum(L"durationMs", PKEY_Media_Duration, 1.0 / 10000);
    addNum(L"sampleRate", PKEY_Audio_SampleRate, 1);
    addNum(L"channels", PKEY_Audio_ChannelCount, 1);
    addNum(L"bits", PKEY_Audio_SampleSize, 1);
    return out + L"}";
}

}  // namespace rebit
