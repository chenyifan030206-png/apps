#pragma once
#include "raster.hpp"
#include "stb_image.h"

namespace rawstudio {
class LegacyFrame {
public:
    explicit LegacyFrame(const char* path) {
        int channels = 0;
        if (!stbi_info(path, &width, &height, &channels))
            throw std::runtime_error("无法识别此照片格式");
        check_size(width, height);
        int decoded_width = 0, decoded_height = 0;
        scene_referred = stbi_is_hdr(path) != 0;
        high_depth_ = !scene_referred && stbi_is_16_bit(path);
        if (scene_referred)
            data_.reset(stbi_loadf(path, &decoded_width, &decoded_height, &channels, 4));
        else if (high_depth_)
            data_.reset(stbi_load_16(path, &decoded_width, &decoded_height, &channels, 4));
        else
            data_.reset(stbi_load(path, &decoded_width, &decoded_height, &channels, 4));
        if (!data_ || width != decoded_width || height != decoded_height)
            throw std::runtime_error("照片像素损坏或编码方式不兼容");
        has_alpha = channels == 2 || channels == 4;
    }
    Pixel pixel(int x, int y) const {
        const size_t index = (size_t(y) * width + x) * 4;
        if (scene_referred) {
            const auto* p = static_cast<const float*>(data_.get()) + index;
            return working_pixel({p[0], p[1], p[2]}, p[3], false, true);
        }
        if (high_depth_) {
            const auto* p = static_cast<const uint16_t*>(data_.get()) + index;
            return working_pixel({p[0] / 65535.f, p[1] / 65535.f, p[2] / 65535.f}, p[3] / 65535.f, false);
        }
        const auto* p = static_cast<const uint8_t*>(data_.get()) + index;
        return working_pixel({p[0] / 255.f, p[1] / 255.f, p[2] / 255.f}, p[3] / 255.f, false);
    }
    int width{}, height{};
    bool scene_referred{}, has_alpha{};

private:
    bool high_depth_{};
    std::unique_ptr<void, decltype(&stbi_image_free)> data_{nullptr, stbi_image_free};
};
} // namespace rawstudio
