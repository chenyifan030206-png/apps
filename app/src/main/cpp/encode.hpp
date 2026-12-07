#pragma once
#include <cstdio>
#include <jpeglib.h>
#include <png.h>
#include <setjmp.h>
#include "raster.hpp"
#include "professional.hpp"

namespace rawstudio {
struct Crop { int x, y, w, h; };
struct Parameters {
    float ev, warmth, tint, contrast, shadows, highlights;
    int crop;
    std::vector<float> pro;
};

inline Crop centered_crop(int w, int h, int mode) {
    const float ratio = mode == 1 ? 1.f : mode == 2 ? 4.f / 5.f : mode == 3 ? 16.f / 9.f : 0.f;
    const int cw = ratio > 0 ? std::min(w, std::max(1, int(std::lround(h * ratio)))) : w;
    const int ch = ratio > 0 ? std::min(h, std::max(1, int(std::lround(w / ratio)))) : h;
    return {(w - cw) / 2, (h - ch) / 2, cw, ch};
}

inline Rgb preview_over_white(Rgb color, float alpha) {
    for (auto& channel : color) channel = 1.f + (channel - 1.f) * alpha;
    return color;
}

template<class Frame>
class OutputImage {
public:
    OutputImage(const Frame& frame, const Parameters& edits)
        : frame_(frame), edits_(edits), matrix_(display_matrix(edits.ev, edits.warmth, edits.tint)), processor_(edits.pro),
          crop(centered_crop(frame.width, frame.height, edits.crop)), alpha(frame.has_alpha) {}
    Pixel pixel(int x, int y) const {
        const int sx = crop.x + x, sy = crop.y + y;
        const auto transform = [&](int ix, int iy) {
            auto p = frame_.pixel(ix, iy);
            p.rgb = display_linear(multiply(matrix_, p.rgb), edits_.contrast, edits_.shadows,
                edits_.highlights, frame_.scene_referred);
            return p;
        };
        auto p = transform(sx, sy);
        if (processor_.active()) {
            p.rgb = processor_.apply(p.rgb, sx, sy, frame_.width, frame_.height,
                (x+.5f)/crop.w, (y+.5f)/crop.h,
                [&](int ix,int iy){ return transform(ix,iy).rgb; });
        }
        return p;
    }
private:
    const Frame& frame_;
    Parameters edits_;
    Matrix matrix_;
    professional::Processor processor_;
public:
    const Crop crop;
    const bool alpha;
};

struct JpegError { jpeg_error_mgr base; jmp_buf jump; };
inline void jpeg_failure(j_common_ptr c) {
    longjmp(reinterpret_cast<JpegError*>(c->err)->jump, 1);
}

template<class Frame>
bool write_jpeg(const OutputImage<Frame>& image, FILE* file, int quality) {
    const auto& crop = image.crop;
    std::vector<JSAMPLE> pixels(size_t(crop.w) * 3);
    const auto& profile = srgb_profile();
    auto codec = std::make_unique<jpeg_compress_struct>();
    JpegError error{};
    codec->err = jpeg_std_error(&error.base);
    error.base.error_exit = jpeg_failure;
    if (setjmp(error.jump)) {
        jpeg_destroy_compress(codec.get());
        return false;
    }
    jpeg_create_compress(codec.get());
    jpeg_stdio_dest(codec.get(), file);
    codec->image_width = crop.w;
    codec->image_height = crop.h;
    codec->input_components = 3;
    codec->in_color_space = JCS_RGB;
    jpeg_set_defaults(codec.get());
    jpeg_set_quality(codec.get(), quality, TRUE);
    jpeg_start_compress(codec.get(), TRUE);
    jpeg_write_icc_profile(codec.get(), profile.data(), unsigned(profile.size()));
    while (codec->next_scanline < codec->image_height) {
        for (int x = 0; x < crop.w; ++x) {
            const auto p = image.pixel(x, int(codec->next_scanline));
            const auto rgb = preview_over_white(p.rgb, p.alpha);
            for (int c = 0; c < 3; ++c) pixels[3 * x + c] = encode(rgb[c]);
        }
        JSAMPROW row = pixels.data();
        jpeg_write_scanlines(codec.get(), &row, 1);
    }
    jpeg_finish_compress(codec.get());
    jpeg_destroy_compress(codec.get());
    return !std::ferror(file);
}

template<class Frame>
bool write_png(const OutputImage<Frame>& image, FILE* file) {
    const auto& crop = image.crop;
    const int channels = image.alpha ? 4 : 3;
    std::vector<uint8_t> row(size_t(crop.w) * channels);
    auto png = png_create_write_struct(PNG_LIBPNG_VER_STRING, nullptr, nullptr, nullptr);
    if (!png) return false;
    auto info = png_create_info_struct(png);
    if (!info || setjmp(png_jmpbuf(png))) {
        png_destroy_write_struct(&png, &info);
        return false;
    }
    png_init_io(png, file);
    png_set_IHDR(png, info, crop.w, crop.h, 8, image.alpha ? PNG_COLOR_TYPE_RGBA : PNG_COLOR_TYPE_RGB,
        PNG_INTERLACE_NONE, PNG_COMPRESSION_TYPE_DEFAULT, PNG_FILTER_TYPE_DEFAULT);
    png_set_sRGB(png, info, PNG_sRGB_INTENT_RELATIVE);
    png_write_info(png, info);
    for (int y = 0; y < crop.h; ++y) {
        for (int x = 0; x < crop.w; ++x) {
            auto* color = row.data() + size_t(x) * channels;
            const auto p = image.pixel(x, y);
            for (int c = 0; c < 3; ++c) color[c] = encode(p.rgb[c]);
            if (image.alpha) color[3] = uint8_t(std::lround(p.alpha * 255.f));
        }
        png_write_row(png, row.data());
    }
    png_write_end(png, info);
    png_destroy_write_struct(&png, &info);
    return !std::ferror(file);
}

template<class Frame>
bool write_tiff(const OutputImage<Frame>& image, const char* path) {
    const auto file = open_tiff(path, "w");
    if (!file) return false;
    auto* tiff = file.get();
    const auto& crop = image.crop;
    const auto& profile = srgb_profile();
    const int channels = image.alpha ? 4 : 3;
    if (!(TIFFSetField(tiff, TIFFTAG_IMAGEWIDTH, crop.w) &&
            TIFFSetField(tiff, TIFFTAG_IMAGELENGTH, crop.h) &&
            TIFFSetField(tiff, TIFFTAG_SAMPLESPERPIXEL, channels) &&
            TIFFSetField(tiff, TIFFTAG_BITSPERSAMPLE, 16) &&
            TIFFSetField(tiff, TIFFTAG_ORIENTATION, ORIENTATION_TOPLEFT) &&
            TIFFSetField(tiff, TIFFTAG_PLANARCONFIG, PLANARCONFIG_CONTIG) &&
            TIFFSetField(tiff, TIFFTAG_PHOTOMETRIC, PHOTOMETRIC_RGB) &&
            TIFFSetField(tiff, TIFFTAG_COMPRESSION, COMPRESSION_LZW) &&
            TIFFSetField(tiff, TIFFTAG_PREDICTOR, PREDICTOR_HORIZONTAL) &&
            TIFFSetField(tiff, TIFFTAG_ROWSPERSTRIP, TIFFDefaultStripSize(tiff, 0)) &&
            TIFFSetField(tiff, TIFFTAG_ICCPROFILE, uint32_t(profile.size()), profile.data())))
        return false;
    uint16_t extra = EXTRASAMPLE_UNASSALPHA;
    if (image.alpha && !TIFFSetField(tiff, TIFFTAG_EXTRASAMPLES, 1, &extra)) return false;
    std::vector<uint16_t> row(size_t(crop.w) * channels);
    for (int y = 0; y < crop.h; ++y) {
        for (int x = 0; x < crop.w; ++x) {
            auto* color = row.data() + size_t(x) * channels;
            const auto p = image.pixel(x, y);
            for (int c = 0; c < 3; ++c) color[c] = uint16_t(std::lround(encode_srgb(p.rgb[c]) * 65535.f));
            if (image.alpha) color[3] = uint16_t(std::lround(p.alpha * 65535.f));
        }
        if (TIFFWriteScanline(tiff, row.data(), y, 0) < 0) return false;
    }
    return TIFFWriteDirectory(tiff) && TIFFFlush(tiff);
}
} // namespace rawstudio
