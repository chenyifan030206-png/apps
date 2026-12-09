#pragma once
#include <jni.h>
#include <android/bitmap.h>
#include <lcms2.h>
#include <tiffio.h>
#include <cstdint>
#include <unistd.h>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <vector>
#include "color.hpp"

namespace rawstudio {
constexpr size_t max_pixels = 45000000;
struct Pixel { Rgb rgb; float alpha = 1.f; };

inline void check_size(uint32_t width, uint32_t height) {
    if (width == 0 || height == 0 || uint64_t(width) * height > max_pixels)
        throw std::runtime_error("照片尺寸无效或超过 4500 万像素");
}

inline float decode_srgb(float encoded) {
    const float v = std::abs(encoded);
    return std::copysign(v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f), encoded);
}

inline Pixel working_pixel(Rgb rgb, float alpha, bool premultiplied, bool linear = false) {
    alpha = std::isfinite(alpha) ? std::clamp(alpha, 0.f, 1.f) : 0.f;
    if (alpha == 0.f) return {{}, 0.f};
    static const Matrix to_working = multiply(xyz_to_rec2020, srgb_to_xyz);
    for (auto& channel : rgb) {
        if (!std::isfinite(channel)) channel = 0.f;
        if (premultiplied) channel /= alpha;
        if (!linear) channel = decode_srgb(channel);
    }
    return {multiply(to_working, rgb), alpha};
}

inline float half_float(uint16_t bits) {
    const int exp = (bits >> 10) & 31;
    const int mantissa = bits & 1023;
    const float magnitude = exp == 0 ? std::ldexp(float(mantissa), -24)
        : exp == 31 ? 0.f : std::ldexp(float(1024 + mantissa), exp - 25);
    return bits & 0x8000 ? -magnitude : magnitude;
}

class BitmapFrame {
public:
    BitmapFrame(JNIEnv* env, jobject image) : env_(env), image_(image) {
        if (!image || AndroidBitmap_getInfo(env, image, &info_) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("无法读取照片像素");
        if (info_.format != ANDROID_BITMAP_FORMAT_RGBA_8888 && info_.format != ANDROID_BITMAP_FORMAT_RGBA_F16)
            throw std::runtime_error("设备返回了不可编辑的像素格式");
        check_size(info_.width, info_.height);
        if (AndroidBitmap_lockPixels(env, image, &pixels_) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("无法读取照片像素");
        width = int(info_.width);
        height = int(info_.height);
        has_alpha = (info_.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) != ANDROID_BITMAP_FLAGS_ALPHA_OPAQUE;
    }
    ~BitmapFrame() { AndroidBitmap_unlockPixels(env_, image_); }
    BitmapFrame(const BitmapFrame&) = delete;

    Pixel pixel(int x, int y) const {
        const auto* row = static_cast<const uint8_t*>(pixels_) + size_t(y) * info_.stride;
        const bool premultiplied = has_alpha &&
            (info_.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) == ANDROID_BITMAP_FLAGS_ALPHA_PREMUL;
        if (info_.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
            const auto* p = row + 4 * x;
            if (!has_alpha) {
                static const auto decoded = [] {
                    std::array<float, 256> values{};
                    for (size_t i = 0; i < values.size(); ++i) values[i] = decode_srgb(float(i) / 255.f);
                    return values;
                }();
                return working_pixel({decoded[p[0]], decoded[p[1]], decoded[p[2]]}, 1.f, false, true);
            }
            return working_pixel({p[0] / 255.f, p[1] / 255.f, p[2] / 255.f},
                has_alpha ? p[3] / 255.f : 1.f, premultiplied);
        }
        const auto* p = reinterpret_cast<const uint16_t*>(row) + 4 * x;
        return working_pixel({half_float(p[0]), half_float(p[1]), half_float(p[2])},
            has_alpha ? half_float(p[3]) : 1.f, premultiplied);
    }
    int width{}, height{};
    bool has_alpha{};
    static constexpr bool scene_referred = false;

private:
    JNIEnv* env_;
    jobject image_;
    AndroidBitmapInfo info_{};
    void* pixels_{};
};

using TiffHandle = std::unique_ptr<TIFF, decltype(&TIFFClose)>;

inline TiffHandle open_tiff(const char* path, const char* mode) {
    auto options = std::unique_ptr<TIFFOpenOptions, decltype(&TIFFOpenOptionsFree)>(
        TIFFOpenOptionsAlloc(), TIFFOpenOptionsFree);
    if (!options) throw std::runtime_error("无法分配 TIFF 缓冲区");
    TIFFOpenOptionsSetMaxSingleMemAlloc(options.get(), 192 * 1024 * 1024LL);
    return TiffHandle(TIFFOpenExt(path, mode, options.get()), TIFFClose);
}

inline TiffHandle open_output_tiff(const char* path, int fd) {
    if (fd < 0) return open_tiff(path, "w");
    auto options = std::unique_ptr<TIFFOpenOptions, decltype(&TIFFOpenOptionsFree)>(
        TIFFOpenOptionsAlloc(), TIFFOpenOptionsFree);
    if (!options) throw std::runtime_error("无法分配 TIFF 缓冲区");
    TIFFOpenOptionsSetMaxSingleMemAlloc(options.get(), 192 * 1024 * 1024LL);
    const int file = dup(fd);
    if (file < 0) return {nullptr, TIFFClose};
    auto* tiff = TIFFFdOpenExt(file, "export", "w", options.get());
    if (!tiff) close(file);
    return {tiff, TIFFClose};
}

inline const std::vector<uint8_t>& srgb_profile() {
    static const auto bytes = [] {
        auto profile = std::unique_ptr<void, decltype(&cmsCloseProfile)>(cmsCreate_sRGBProfile(), cmsCloseProfile);
        cmsUInt32Number size = 0;
        if (!profile || !cmsSaveProfileToMem(profile.get(), nullptr, &size))
            throw std::runtime_error("无法创建输出 ICC 配置");
        std::vector<uint8_t> data(size);
        if (!cmsSaveProfileToMem(profile.get(), data.data(), &size))
            throw std::runtime_error("无法写入输出 ICC 配置");
        data.resize(size);
        return data;
    }();
    return bytes;
}

class TiffFrame {
public:
    explicit TiffFrame(const char* path) {
        const auto file = open_tiff(path, "r");
        if (!file) throw std::runtime_error("无法打开 TIFF");
        uint32_t cols = 0, rows = 0;
        TIFFGetField(file.get(), TIFFTAG_IMAGEWIDTH, &cols);
        TIFFGetField(file.get(), TIFFTAG_IMAGELENGTH, &rows);
        check_size(cols, rows);
        columns_ = int(cols);
        rows_ = int(rows);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_ORIENTATION, &orientation_);
        const bool rotated = orientation_ >= ORIENTATION_LEFTTOP && orientation_ <= ORIENTATION_LEFTBOT;
        width = rotated ? rows_ : columns_;
        height = rotated ? columns_ : rows_;
        uint16_t bits = 0, samples = 0, photo = 0, planar = 0, sample_format = 0, extras = 0;
        uint16_t* extra_types = nullptr;
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_BITSPERSAMPLE, &bits);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_SAMPLESPERPIXEL, &samples);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_PHOTOMETRIC, &photo);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_PLANARCONFIG, &planar);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_SAMPLEFORMAT, &sample_format);
        TIFFGetFieldDefaulted(file.get(), TIFFTAG_EXTRASAMPLES, &extras, &extra_types);
        const bool gray = photo == PHOTOMETRIC_MINISWHITE || photo == PHOTOMETRIC_MINISBLACK;
        const bool rgb = photo == PHOTOMETRIC_RGB;
        const int color_channels = gray ? 1 : 3;
        has_alpha = extras > 0 && extra_types && (extra_types[0] == EXTRASAMPLE_ASSOCALPHA ||
            extra_types[0] == EXTRASAMPLE_UNASSALPHA);
        const bool direct = (gray || rgb) && (bits == 8 || bits == 16) &&
            samples == color_channels + int(has_alpha) && planar == PLANARCONFIG_CONTIG &&
            sample_format == SAMPLEFORMAT_UINT && !TIFFIsTiled(file.get());
        if (!direct) {
            // Decode tiles, palettes, YCbCr and other TIFF photometrics using libtiff's RGBA conversion.
            rgba_.resize(size_t(cols) * rows);
            TIFFSetField(file.get(), TIFFTAG_ORIENTATION, ORIENTATION_TOPLEFT);
            if (!TIFFReadRGBAImageOriented(file.get(), cols, rows, rgba_.data(), ORIENTATION_TOPLEFT, 1))
                throw std::runtime_error("无法解码 TIFF 压缩或像素布局");
            set_profile(file.get(), false);
            return;
        }
        gray_ = gray;
        invert_ = photo == PHOTOMETRIC_MINISWHITE;
        associated_ = has_alpha && extra_types[0] == EXTRASAMPLE_ASSOCALPHA;
        samples_ = samples;
        bytes_ = bits / 8;
        stride_ = TIFFScanlineSize64(file.get());
        if (stride_ < size_t(cols) * samples_ * bytes_ || stride_ * rows > 360000000)
            throw std::runtime_error("TIFF 行大小无效");
        data_.resize(stride_ * rows);
        for (uint32_t row = 0; row < rows; ++row) {
            if (TIFFReadScanline(file.get(), data_.data() + row * stride_, row) < 0)
                throw std::runtime_error("TIFF 图像行损坏");
        }
        set_profile(file.get(), gray);
    }

    Pixel pixel(int x, int y) const {
        switch (orientation_) {
            case ORIENTATION_TOPRIGHT: x = columns_ - 1 - x; break;
            case ORIENTATION_BOTRIGHT: x = columns_ - 1 - x; y = rows_ - 1 - y; break;
            case ORIENTATION_BOTLEFT: y = rows_ - 1 - y; break;
            case ORIENTATION_LEFTTOP: std::swap(x, y); break;
            case ORIENTATION_RIGHTTOP: std::swap(x, y); y = rows_ - 1 - y; break;
            case ORIENTATION_RIGHTBOT: std::swap(x, y); x = columns_ - 1 - x; y = rows_ - 1 - y; break;
            case ORIENTATION_LEFTBOT: std::swap(x, y); x = columns_ - 1 - x; break;
        }
        if (!rgba_.empty()) {
            const auto v = rgba_[size_t(y) * columns_ + x];
            return convert({TIFFGetR(v) / 255.f, TIFFGetG(v) / 255.f, TIFFGetB(v) / 255.f},
                has_alpha ? TIFFGetA(v) / 255.f : 1.f, has_alpha);
        }
        const auto* p = data_.data() + size_t(y) * stride_ + size_t(x) * samples_ * bytes_;
        auto sample = [&](int c) {
            if (bytes_ == 1) return p[c] / 255.f;
            uint16_t value;
            std::memcpy(&value, p + 2 * c, sizeof(value));
            return value / 65535.f;
        };
        const float first = invert_ ? 1.f - sample(0) : sample(0);
        return convert(gray_ ? Rgb{first, first, first} : Rgb{first, sample(1), sample(2)},
            has_alpha ? sample(samples_ - 1) : 1.f, associated_);
    }
    int width{}, height{};
    bool has_alpha{};
    static constexpr bool scene_referred = false;

private:
    int columns_{}, rows_{}, samples_{}, bytes_{};
    uint16_t orientation_{};
    size_t stride_{};
    bool gray_{}, invert_{}, associated_{};
    std::vector<uint8_t> data_;
    std::vector<uint32_t> rgba_;
    std::unique_ptr<void, decltype(&cmsDeleteTransform)> transform_{nullptr, cmsDeleteTransform};

    void set_profile(TIFF* file, bool gray) {
        uint32_t count = 0;
        void* data = nullptr;
        if (!TIFFGetField(file, TIFFTAG_ICCPROFILE, &count, &data) || !data || count > 16 * 1024 * 1024) return;
        using Profile = std::unique_ptr<void, decltype(&cmsCloseProfile)>;
        Profile input(cmsOpenProfileFromMem(data, count), cmsCloseProfile);
        Profile output(cmsCreate_sRGBProfile(), cmsCloseProfile);
        if (!input || !output || cmsGetColorSpace(input.get()) != (gray ? cmsSigGrayData : cmsSigRgbData)) return;
        transform_.reset(cmsCreateTransform(input.get(), gray ? TYPE_GRAY_FLT : TYPE_RGB_FLT,
            output.get(), TYPE_RGB_FLT, INTENT_RELATIVE_COLORIMETRIC, cmsFLAGS_BLACKPOINTCOMPENSATION));
    }

    Pixel convert(Rgb rgb, float alpha, bool associated) const {
        if (!transform_ || alpha == 0.f) return working_pixel(rgb, alpha, associated);
        if (associated) for (auto& c : rgb) c /= alpha;
        Rgb output{};
        cmsDoTransform(transform_.get(), rgb.data(), output.data(), 1);
        return working_pixel(output, alpha, false);
    }
};
} // namespace rawstudio
