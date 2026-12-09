#pragma once

#include <android/log.h>
#include <android/trace.h>
#include <chrono>

namespace rawstudio {
class NativeTrace {
public:
    explicit NativeTrace(const char* name) : enabled_(ATrace_isEnabled()) {
        if (enabled_) ATrace_beginSection(name);
    }
    ~NativeTrace() { if (enabled_) ATrace_endSection(); }
private:
    bool enabled_;
};

struct ExportRowTimings {
    using Clock = std::chrono::steady_clock;
    Clock::duration render{};
    Clock::duration encode{};
    ~ExportRowTimings() {
        using namespace std::chrono;
        __android_log_print(ANDROID_LOG_INFO, "QyExport", "strip_render_ms=%.3f encoder_rows_ms=%.3f",
            duration<double, std::milli>(render).count(), duration<double, std::milli>(encode).count());
    }
};
} // namespace rawstudio
