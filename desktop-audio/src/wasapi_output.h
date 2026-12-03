#pragma once

#include <string>

#include "output.h"

namespace rebit {

// JSON array of active render endpoints: id, name, default flag, the shared-mode mix
// format, and which rate / bit-depth pairs exclusive mode accepts.
std::wstring wasapiListJson();

// Opens a WASAPI endpoint ("" = default). Exclusive takes the source rate and depth as they
// are (bit-perfect) or throws; shared needs the mix rate (Java resamples to it).
Output* openWasapi(const std::wstring& deviceId, bool exclusive, int rate, int srcBits, int channels, int bufferMs);

}  // namespace rebit
