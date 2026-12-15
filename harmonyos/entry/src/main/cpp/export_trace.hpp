#pragma once
#include <chrono>
namespace rawstudio {
class NativeTrace {
public:
    explicit NativeTrace(const char*) {}
};
struct ExportRowTimings {
    using Clock=std::chrono::steady_clock;
    Clock::duration render{}, encode{};
};
}
