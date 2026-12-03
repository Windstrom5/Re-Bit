#pragma once

#include <cstdint>
#include <string>
#include <vector>

struct IMFSourceReader;

namespace rebit {

// Windows Media Foundation decoder for FLAC, ALAC, MP3, AAC and WAV. Lossless sources come
// out as integer PCM at their own bit depth (bit-exact); lossy ones as 24-bit PCM.
class MfDecoder {
public:
    ~MfDecoder();
    void open(const std::wstring& path);
    int read(uint8_t* dst, int len);  // bytes, or -1 at the end
    void seek(int64_t ms);

    int rate = 0, bits = 0, channels = 0;
    int64_t durationMs = 0;
    bool lossless = false;

private:
    IMFSourceReader* reader_ = nullptr;
    std::vector<uint8_t> pending_;
    size_t pendingOff_ = 0;
    bool eof_ = false;
};

// Title / artist / album / track / duration / format from the Windows property system,
// as a JSON object (missing fields left out).
std::wstring readTagsJson(const std::wstring& path);

}  // namespace rebit
