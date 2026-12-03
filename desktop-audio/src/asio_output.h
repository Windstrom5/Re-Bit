#pragma once

#include <string>

#include "output.h"

namespace rebit {

// JSON array of installed ASIO drivers: [{"name": "..."}].
std::wstring asioListJson();

// Loads and opens an ASIO driver. Only one ASIO driver can be loaded per process (the
// interface has no per-driver context), so opening a second one throws. With dsd, the
// driver is switched to its native DSD mode and fed raw DSD (from Java's DoP stream);
// rate is then the DSD rate (2822400 for DSD64).
Output* openAsio(const std::string& driver, int rate, int srcBits, int channels, bool dsd);

// The driver's own settings window (buffer size, clock). Uses the open driver if it's this
// one; otherwise loads it for the panel and unloads it afterwards.
void asioControlPanel(const std::string& driver);

}  // namespace rebit
