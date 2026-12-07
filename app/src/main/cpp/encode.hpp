#pragma once
#include <cstdio>
#include <jpeglib.h>
#include <png.h>
#include <setjmp.h>
#include "raster.hpp"
#include "local_edits.hpp"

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

inline Crop custom_crop(Crop base,const local_edits::Edits& local) {
    const auto& g=local.g;
    const int left=std::clamp(int(std::lround(g[4]*base.w)),0,base.w-1);
    const int top=std::clamp(int(std::lround(g[5]*base.h)),0,base.h-1);
    const int right=std::clamp(int(std::lround(g[6]*base.w)),left+1,base.w);
    const int bottom=std::clamp(int(std::lround(g[7]*base.h)),top+1,base.h);
    return {base.x+left,base.y+top,right-left,bottom-top};
}

inline Crop rotate_bounds(Crop source,int turns) {
    return {0,0,turns%2?source.h:source.w,turns%2?source.w:source.h};
}

template<class Frame>
class OutputImage {
public:
    OutputImage(const Frame& frame, const Parameters& edits)
        : frame_(frame), edits_(edits), matrix_(display_matrix(edits.ev, edits.warmth, edits.tint)), processor_(edits.pro),
          local_(edits.pro), source_(custom_crop(centered_crop(frame.width, frame.height, edits.crop),local_)),
          crop(rotate_bounds(source_,local_.turns())), alpha(frame.has_alpha) {}
    Pixel pixel(int x, int y) const {
        const float u=(x+.5f)/crop.w, v=(y+.5f)/crop.h;
        const auto mapped=local_.transform()?local_.source(u,v,source_.w,source_.h):
            std::array<float,2>{float(x),float(y)};
        const float fx=std::clamp(mapped[0]+source_.x,0.f,float(frame_.width-1));
        const float fy=std::clamp(mapped[1]+source_.y,0.f,float(frame_.height-1));
        const int sx=int(fx), sy=int(fy);
        const auto transform = [&](int ix, int iy) {
            auto p = frame_.pixel(ix, iy);
            p.rgb = display_linear(multiply(matrix_, p.rgb), edits_.contrast, edits_.shadows,
                edits_.highlights, frame_.scene_referred);
            return p;
        };
        auto p = transform(sx, sy);
        if (local_.transform()) {
            const int nx=std::min(sx+1,frame_.width-1), ny=std::min(sy+1,frame_.height-1);
            const auto tx=transform(nx,sy), ty=transform(sx,ny), txy=transform(nx,ny);
            const float a=fx-sx,b=fy-sy;
            const auto blend=[&](float p0,float px,float py,float pxy) {
                return professional::mix(professional::mix(p0,px,a),professional::mix(py,pxy,a),b);
            };
            for(int c=0;c<3;++c) {
                const float premultiplied=blend(p.rgb[c]*p.alpha,tx.rgb[c]*tx.alpha,ty.rgb[c]*ty.alpha,txy.rgb[c]*txy.alpha);
                const float opacity=blend(p.alpha,tx.alpha,ty.alpha,txy.alpha);
                p.rgb[c]=opacity>0.f?premultiplied/opacity:0.f;
            }
            p.alpha=blend(p.alpha,tx.alpha,ty.alpha,txy.alpha);
        }
        const auto original=p.rgb;
        const auto sample=[&](int ix,int iy){return transform(ix,iy).rgb;};
        if (processor_.active()) {
            p.rgb = processor_.apply(p.rgb, sx, sy, frame_.width, frame_.height,
                u,v,sample);
        }
        p.rgb=local_.adjust(p.rgb,original,int(std::round(fx)),int(std::round(fy)),frame_.width,frame_.height,sample);
        return p;
    }
private:
    const Frame& frame_;
    Parameters edits_;
    Matrix matrix_;
    professional::Processor processor_;
    local_edits::Edits local_;
    const Crop source_;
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
