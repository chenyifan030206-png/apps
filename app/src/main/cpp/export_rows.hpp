#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <sys/resource.h>
#include <thread>
#include <vector>
#include "export_trace.hpp"

namespace rawstudio {
struct ExportControl {
    std::atomic<bool> cancelled{false};
    std::atomic<int> phase{0};
    std::atomic<int> completed{0};
    std::atomic<int> total{0};
};

template<class Sample, class Render>
class ExportRows {
    static constexpr int strip_rows = 32;
    static constexpr int slots = 3;
    struct Strip {
        std::vector<Sample> data;
        bool ready = false;
    };

public:
    ExportRows(int row_size, int height, int workers, Render render, ExportRowTimings& timing, ExportControl* control)
        : row_size_(row_size), height_(height), render_(render), timing_(timing), control_(control) {
        if (!workers) {
            single_.resize(row_size_);
        } else {
            for (auto& slot : strips_) slot.data.resize(size_t(row_size_) * std::min(height_, strip_rows));
            try {
                for (int i = 0; i < workers; ++i) threads_.emplace_back([this, i] { produce(i); });
            } catch (...) {
                stop();
                throw;
            }
        }
    }

    ~ExportRows() { stop(); }

    Sample* row(int y) {
        if (cancelled()) return nullptr;
        if (threads_.empty()) {
            const auto start = ExportRowTimings::Clock::now();
            render_(0, y, single_.data());
            timing_.render += ExportRowTimings::Clock::now() - start;
            return single_.data();
        }
        const int index = y / strip_rows;
        std::unique_lock lock(mutex_);
        if (index > consumed_) {
            strips_[consumed_ % slots].ready = false;
            consumed_ = index;
            changed_.notify_all();
        }
        auto& strip = strips_[index % slots];
        changed_.wait(lock, [&] { return stopped_ || strip.ready || cancelled(); });
        if (stopped_ || cancelled()) return nullptr;
        return strip.data.data() + size_t(y % strip_rows) * row_size_;
    }

    void progress(int rows) {
        if (control_) control_->completed.store(rows, std::memory_order_relaxed);
    }

private:
    bool cancelled() const { return control_ && control_->cancelled.load(std::memory_order_relaxed); }

    void stop() {
        {
            std::lock_guard lock(mutex_);
            stopped_ = true;
        }
        changed_.notify_all();
        for (auto& worker : threads_) worker.join();
    }

    void produce(int worker) {
        setpriority(PRIO_PROCESS, 0, 8);
        try {
            while (true) {
                int index;
                {
                    std::unique_lock lock(mutex_);
                    changed_.wait(lock, [&] { return stopped_ || cancelled() || next_ < consumed_ + slots; });
                    if (stopped_ || cancelled() || next_ * strip_rows >= height_) return;
                    index = next_++;
                }
                auto& strip = strips_[index % slots];
                const int first = index * strip_rows;
                const int end = std::min(height_, first + strip_rows);
                const NativeTrace trace("qy.export.strip_render");
                const auto start = ExportRowTimings::Clock::now();
                for (int y = first; y < end && !cancelled(); ++y)
                    render_(worker, y, strip.data.data() + size_t(y - first) * row_size_);
                {
                    std::lock_guard lock(mutex_);
                    timing_.render += ExportRowTimings::Clock::now() - start;
                    strip.ready = true;
                }
                changed_.notify_all();
            }
        } catch (...) {
            {
                std::lock_guard lock(mutex_);
                stopped_ = true;
            }
            changed_.notify_all();
        }
    }

    int row_size_, height_;
    Render render_;
    ExportRowTimings& timing_;
    ExportControl* control_;
    std::vector<Sample> single_;
    std::array<Strip, slots> strips_;
    std::vector<std::thread> threads_;
    std::mutex mutex_;
    std::condition_variable changed_;
    int next_ = 0, consumed_ = 0;
    bool stopped_ = false;
};

template<class Sample, class Image, class Render>
auto export_rows(const Image& image, int channels, int workers, ExportRowTimings& timing, ExportControl* control,
                 Render render) {
    std::vector<Image> copies(workers > 0 ? workers : 0, image);
    auto render_row = [&image, render, copies = std::move(copies)](int worker, int y, Sample* row) {
        render(copies.empty() ? image : copies[worker], y, row);
    };
    return ExportRows<Sample, decltype(render_row)>(image.crop.w * channels, image.crop.h,
        workers, std::move(render_row), timing, control);
}
} // namespace rawstudio
