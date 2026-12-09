#pragma once

#include "export_rows.hpp"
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
    int destination=0;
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

inline Rgb export_gamut(const Rgb& rgb,int destination) {
    static constexpr Matrix p3{{{2.4934969f,-.9313836f,-.4027108f},
        {-.8294890f,1.7626641f,.0236247f},{.0358458f,-.0761724f,.9568845f}}};
    static constexpr Matrix adobe{{{2.0415879f,-.5650070f,-.3447314f},
        {-.9692436f,1.8759675f,.0415551f},{.0134443f,-.1183624f,1.0151749f}}};
    static const Matrix p3_from_srgb=multiply(p3,srgb_to_xyz);
    static const Matrix adobe_from_srgb=multiply(adobe,srgb_to_xyz);
    if(destination==0) return rgb;
    return professional::gamut(multiply(destination==1?p3_from_srgb:adobe_from_srgb,rgb));
}

inline float export_transfer(float value,int destination) {
    return destination==2?std::pow(std::clamp(value,0.f,1.f),256.f/563.f):encode_srgb(value);
}

inline const std::vector<uint8_t>& output_profile(int destination) {
    static const auto build=[](bool adobe) {
        cmsCIExyY white{.3127,.329,1.0};
        cmsCIExyYTRIPLE primaries{{adobe?.64:.68,adobe?.33:.32,1.},
            {adobe?.21:.265,adobe?.71:.69,1.},{.15,.06,1.}};
        const double trc[7]={2.4,1./1.055,.055/1.055,1./12.92,.04045,0.,0.};
        using Curve=std::unique_ptr<cmsToneCurve,decltype(&cmsFreeToneCurve)>;
        Curve curve(adobe?cmsBuildGamma(nullptr,563./256.):cmsBuildParametricToneCurve(nullptr,4,trc),cmsFreeToneCurve);
        if (!curve) throw std::runtime_error("无法创建输出传递曲线");
        cmsToneCurve* rgb[3]={curve.get(),curve.get(),curve.get()};
        auto profile=std::unique_ptr<void,decltype(&cmsCloseProfile)>(cmsCreateRGBProfile(&white,&primaries,rgb),cmsCloseProfile);
        if(!profile) throw std::runtime_error("无法创建输出 ICC");
        cmsSetProfileVersion(profile.get(),2.4);
        auto name=std::unique_ptr<cmsMLU,decltype(&cmsMLUfree)>(cmsMLUalloc(nullptr,1),cmsMLUfree);
        if(!name || !cmsMLUsetASCII(name.get(),"en","US",adobe?"Adobe RGB (1998)":"Display P3") ||
            !cmsWriteTag(profile.get(),cmsSigProfileDescriptionTag,name.get())) throw std::runtime_error("无法命名输出 ICC");
        cmsUInt32Number size=0;
        if(!cmsSaveProfileToMem(profile.get(),nullptr,&size)||!size) throw std::runtime_error("无法生成输出 ICC");
        std::vector<uint8_t> bytes(size);
        if(!cmsSaveProfileToMem(profile.get(),bytes.data(),&size)) throw std::runtime_error("无法保存输出 ICC");
        return bytes;
    };
    if(destination==2){static const auto profile=build(true);return profile;}
    if(destination==1){static const auto profile=build(false);return profile;}
    return srgb_profile();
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

inline Crop plane_crop(Crop plane, const std::array<float,4>& edges) {
    const int left = std::clamp(int(std::lround(edges[0]*plane.w)), 0, plane.w-1);
    const int top = std::clamp(int(std::lround(edges[1]*plane.h)), 0, plane.h-1);
    const int right = std::clamp(int(std::lround(edges[2]*plane.w)), left+1, plane.w);
    const int bottom = std::clamp(int(std::lround(edges[3]*plane.h)), top+1, plane.h);
    return {left, top, right-left, bottom-top};
}

template<class Frame>
class OutputImage {
public:
    OutputImage(const Frame& frame, const Parameters& edits, bool cache_preview_samples = false, bool cache_export_samples = false)
        : frame_(frame), edits_(edits), matrix_(display_matrix(edits.ev, edits.warmth, edits.tint)), processor_(edits.pro),
          local_(edits.pro), source_(custom_crop(centered_crop(frame.width, frame.height, edits.crop),local_)),
          plane_(rotate_bounds(source_,local_.turns())), transform_(local_.prepare_source(source_.w,source_.h)), exponent_(std::exp2(.55f * edits.contrast)), transformed_(local_.transform()),
          limit_gamut_(edits.destination == 0 || processor_.active() || local_.has_layers()),
          samples_((cache_preview_samples || cache_export_samples) && !transformed_ &&
                   (processor_.samples_neighbors() || local_.samples_neighbors())
              ? size_t(frame.width) * std::min(frame.height, cache_rows) : 0),
          spatial_samples_(cache_export_samples && transformed_ ? sample_block_count * sample_block_area : 0),
          crop(plane_crop(plane_,local_.output_crop)), alpha(frame.has_alpha), destination(edits.destination) {}
    Pixel pixel(int x, int y) const {
        const float u=(crop.x+x+.5f)/plane_.w, v=(crop.y+y+.5f)/plane_.h;
        float fx, fy;
        auto p = original_pixel(x, y, fx, fy);
        const int sx = int(fx), sy = int(fy);
        const auto original=p.rgb;
        const auto sample=[&](int ix,int iy){return base_pixel(ix,iy).rgb;};
        if (processor_.active()) {
            p.rgb = processor_.apply(p.rgb, sx, sy, frame_.width, frame_.height,
                u,v,sample);
        }
        if (local_.has_layers())
            p.rgb=local_.adjust(p.rgb,original,int(std::round(fx)),int(std::round(fy)),frame_.width,frame_.height,sample);
        p.rgb=export_gamut(p.rgb,destination);
        return p;
    }
    float overlay_coverage(int x, int y) const {
        float fx, fy;
        const auto p = original_pixel(x, y, fx, fy);
        return local_.overlay_coverage(int(std::round(fx)), int(std::round(fy)), frame_.width, frame_.height, p.rgb);
    }

private:
    const Frame& frame_;
    Parameters edits_;
    Matrix matrix_;
    professional::Processor processor_;
    local_edits::Edits local_;
    const Crop source_, plane_;
    const local_edits::Edits::SourceTransform transform_;
    const float exponent_;
    const bool transformed_, limit_gamut_;
    // Preview scanlines revisit the same source pixels for neighborhood effects.
    static constexpr int cache_rows = 64;
    static constexpr int sample_block_edge = 16;
    static constexpr int sample_block_area = sample_block_edge * sample_block_edge;
    static constexpr int sample_block_count = 512;
    struct Sample { Pixel pixel{}; int address = -1; };
    mutable std::vector<Sample> samples_, spatial_samples_;

    Pixel original_pixel(int x, int y, float& fx, float& fy) const {
        const float u=(crop.x+x+.5f)/plane_.w, v=(crop.y+y+.5f)/plane_.h;
        const auto mapped=transformed_?transform_.at(u,v):
            std::array<float,2>{float(x+crop.x),float(y+crop.y)};
        fx=std::clamp(mapped[0]+source_.x,0.f,float(frame_.width-1));
        fy=std::clamp(mapped[1]+source_.y,0.f,float(frame_.height-1));
        const int sx=int(fx), sy=int(fy);
        const auto transform = [&](int ix, int iy) { return base_pixel(ix, iy); };
        auto p = transform(sx, sy);
        if (transformed_) {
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
        return p;
    }

    Pixel base_pixel(int x, int y) const {
        Sample* cached = nullptr;
        const int address = y * frame_.width + x;
        if (!samples_.empty()) {
            cached = &samples_[size_t(y % cache_rows) * frame_.width + x];
        } else if (!spatial_samples_.empty()) {
            const int block = (x / sample_block_edge + 241 * (y / sample_block_edge)) % sample_block_count;
            cached = &spatial_samples_[size_t(block) * sample_block_area
                + (y % sample_block_edge) * sample_block_edge + x % sample_block_edge];
        }
        if (cached && cached->address == address) return cached->pixel;
        auto p = frame_.pixel(x, y);
        p.rgb = display_linear_with_exponent(multiply(matrix_, p.rgb), exponent_, edits_.shadows,
            edits_.highlights, frame_.scene_referred, limit_gamut_);
        if (cached) *cached = {p, address};
        return p;
    }
public:
    const Crop crop;
    const bool alpha;
    const int destination;
};

struct JpegError { jpeg_error_mgr base; jmp_buf jump; };
inline void jpeg_failure(j_common_ptr c) {
    longjmp(reinterpret_cast<JpegError*>(c->err)->jump, 1);
}

struct WatermarkInput {
    const BitmapFrame& stamp;
    const std::vector<float>& layout;
};

template<class Image>
class WatermarkedImage {
    const Image base_;
    const BitmapFrame& stamp_;
    const int border_, footer_;
    const Rgb background_;
    const float left_, top_, width_, height_;

    static Rgb stamp_rgb(const Rgb& working, int space) {
        static const Matrix to_srgb = multiply(xyz_to_srgb, rec2020_to_xyz);
        return export_gamut(multiply(to_srgb, working), space);
    }

    static Pixel over(Pixel foreground, Pixel background) {
        const float contribution = background.alpha * (1.f - foreground.alpha);
        const float total = foreground.alpha + contribution;
        if (total <= 0.f) return {{}, 0.f};
        for (int i = 0; i < 3; ++i)
            foreground.rgb[i] = (foreground.rgb[i] * foreground.alpha + background.rgb[i] * contribution) / total;
        foreground.alpha = total;
        return foreground;
    }

public:
    const Crop crop;
    const bool alpha;
    const int destination;

    WatermarkedImage(const Image& image, const WatermarkInput& mark)
        : base_(image), stamp_(mark.stamp),
          border_(std::lround(mark.layout[0] * std::min(image.crop.w, image.crop.h))),
          footer_(std::lround(mark.layout[1] * std::min(image.crop.w, image.crop.h))),
          background_(export_gamut({decode_srgb(mark.layout[2]), decode_srgb(mark.layout[3]),
                                   decode_srgb(mark.layout[4])}, image.destination)),
          left_(mark.layout[5]), top_(mark.layout[6]), width_(mark.layout[7]), height_(mark.layout[8]),
          crop{0, 0, image.crop.w + 2 * border_, image.crop.h + 2 * border_ + footer_},
          alpha(image.alpha && border_ == 0 && footer_ == 0), destination(image.destination) {}

    Pixel pixel(int x, int y) const {
        Pixel value{background_, 1.f};
        const int bx = x - border_, by = y - border_;
        if (bx >= 0 && bx < base_.crop.w && by >= 0 && by < base_.crop.h) {
            const Pixel source = base_.pixel(bx, by);
            value = !alpha && source.alpha < 1.f ? over(source, value) : source;
        }
        const float u = ((x + .5f) / crop.w - left_) / width_;
        const float v = ((y + .5f) / crop.h - top_) / height_;
        if (u >= 0.f && u < 1.f && v >= 0.f && v < 1.f) {
            Pixel stamp = stamp_.pixel(std::min(stamp_.width - 1, int(u * stamp_.width)),
                                       std::min(stamp_.height - 1, int(v * stamp_.height)));
            if (stamp.alpha > 0.f) {
                stamp.rgb = stamp_rgb(stamp.rgb, destination);
                value = over(stamp, value);
            }
        }
        return value;
    }
};

template<class Image>
bool write_jpeg(const Image& image, FILE* file, int quality, ExportRowTimings& timing, int workers, ExportControl* control) {
    const auto& crop = image.crop;
    auto rows = export_rows<JSAMPLE>(image, 3, workers, timing, control, [](const Image& frame, int y, JSAMPLE* row) {
        for (int x = 0; x < frame.crop.w; ++x) {
            const auto p = frame.pixel(x, y);
            const auto rgb = preview_over_white(p.rgb, p.alpha);
            for (int c = 0; c < 3; ++c)
                row[3 * x + c] = uint8_t(std::lround(export_transfer(rgb[c], frame.destination) * 255.f));
        }
    });
    const auto& profile = output_profile(image.destination);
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
        JSAMPROW row = rows.row(int(codec->next_scanline));
        if (!row) {
            jpeg_destroy_compress(codec.get());
            return false;
        }
        const auto start = ExportRowTimings::Clock::now();
        if (jpeg_write_scanlines(codec.get(), &row, 1) != 1) {
            jpeg_destroy_compress(codec.get());
            return false;
        }
        timing.encode += ExportRowTimings::Clock::now() - start;
        rows.progress(int(codec->next_scanline));
    }
    jpeg_finish_compress(codec.get());
    jpeg_destroy_compress(codec.get());
    return !std::ferror(file);
}

template<class Image>
bool write_png(const Image& image, FILE* file, ExportRowTimings& timing, int workers, ExportControl* control) {
    const auto& crop = image.crop;
    const int channels = image.alpha ? 4 : 3;
    auto rows = export_rows<uint8_t>(image, channels, workers, timing, control,
        [channels](const Image& frame, int y, uint8_t* row) {
            for (int x = 0; x < frame.crop.w; ++x) {
                auto* color = row + size_t(x) * channels;
                const auto p = frame.pixel(x, y);
                for (int c = 0; c < 3; ++c)
                    color[c] = uint8_t(std::lround(export_transfer(p.rgb[c], frame.destination) * 255.f));
                if (frame.alpha) color[3] = uint8_t(std::lround(p.alpha * 255.f));
            }
        });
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
    if (image.destination==0) png_set_sRGB(png, info, PNG_sRGB_INTENT_RELATIVE);
    else {
        const auto& icc=output_profile(image.destination);
        png_set_iCCP(png,info,image.destination==1?"Display P3":"Adobe RGB",PNG_COMPRESSION_TYPE_BASE,icc.data(),icc.size());
    }
    png_write_info(png, info);
    for (int y = 0; y < crop.h; ++y) {
        auto* row = rows.row(y);
        if (!row) {
            png_destroy_write_struct(&png, &info);
            return false;
        }
        const auto start = ExportRowTimings::Clock::now();
        png_write_row(png, row);
        timing.encode += ExportRowTimings::Clock::now() - start;
        rows.progress(y + 1);
    }
    png_write_end(png, info);
    png_destroy_write_struct(&png, &info);
    return !std::ferror(file);
}

template<class Image>
bool write_tiff(const Image& image, const char* path, int fd, ExportRowTimings& timing, int workers, ExportControl* control) {
    const auto file = open_output_tiff(path, fd);
    if (!file) return false;
    auto* tiff = file.get();
    const auto& crop = image.crop;
    const auto& profile = output_profile(image.destination);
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
    auto rows = export_rows<uint16_t>(image, channels, workers, timing, control,
        [channels](const Image& frame, int y, uint16_t* row) {
            for (int x = 0; x < frame.crop.w; ++x) {
                auto* color = row + size_t(x) * channels;
                const auto p = frame.pixel(x, y);
                for (int c = 0; c < 3; ++c)
                    color[c] = uint16_t(std::lround(export_transfer(p.rgb[c], frame.destination) * 65535.f));
                if (frame.alpha) color[3] = uint16_t(std::lround(p.alpha * 65535.f));
            }
        });
    for (int y = 0; y < crop.h; ++y) {
        auto* row = rows.row(y);
        if (!row) {
            return false;
        }
        const auto start = ExportRowTimings::Clock::now();
        if (TIFFWriteScanline(tiff, row, y, 0) < 0) return false;
        timing.encode += ExportRowTimings::Clock::now() - start;
        rows.progress(y + 1);
    }
    return TIFFWriteDirectory(tiff) && TIFFFlush(tiff);
}
} // namespace rawstudio
