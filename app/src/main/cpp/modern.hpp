#pragma once
#include "raster.hpp"
#include <fstream>
#include <jxl/decode.h>
#include <openjpeg.h>

namespace rawstudio {
class ColorTransform {
public:
    void read(const void* bytes, size_t size, bool gray) {
        if (!bytes || !size || size > 16 * 1024 * 1024) return;
        using Profile = std::unique_ptr<void, decltype(&cmsCloseProfile)>;
        Profile input(cmsOpenProfileFromMem(bytes, cmsUInt32Number(size)), cmsCloseProfile);
        Profile output(cmsCreate_sRGBProfile(), cmsCloseProfile);
        if (!input || !output || cmsGetColorSpace(input.get()) != (gray ? cmsSigGrayData : cmsSigRgbData)) return;
        transform_.reset(cmsCreateTransform(input.get(), gray ? TYPE_GRAY_FLT : TYPE_RGB_FLT,
            output.get(), TYPE_RGB_FLT, INTENT_RELATIVE_COLORIMETRIC, cmsFLAGS_BLACKPOINTCOMPENSATION));
    }
    Pixel pixel(Rgb rgb, float alpha) const {
        if (!transform_ || alpha == 0.f) return working_pixel(rgb, alpha, false);
        Rgb output{};
        cmsDoTransform(transform_.get(), rgb.data(), output.data(), 1);
        return working_pixel(output, alpha, false);
    }
private:
    std::unique_ptr<void, decltype(&cmsDeleteTransform)> transform_{nullptr, cmsDeleteTransform};
};

class Jpeg2000Frame {
public:
    Jpeg2000Frame(const char* path, bool codestream) {
        using Codec = std::unique_ptr<opj_codec_t, decltype(&opj_destroy_codec)>;
        using Stream = std::unique_ptr<opj_stream_t, decltype(&opj_stream_destroy)>;
        Codec codec(opj_create_decompress(codestream ? OPJ_CODEC_J2K : OPJ_CODEC_JP2), opj_destroy_codec);
        Stream stream(opj_stream_create_default_file_stream(path, OPJ_TRUE), opj_stream_destroy);
        opj_dparameters_t config{};
        opj_set_default_decoder_parameters(&config);
        opj_image_t* decoded = nullptr;
        if (!codec || !stream || !opj_setup_decoder(codec.get(), &config))
            throw std::runtime_error("无法打开 JPEG 2000");
        const bool read = opj_read_header(stream.get(), codec.get(), &decoded);
        image_.reset(decoded);
        if (!read || !image_ || image_->x1 < image_->x0 || image_->y1 < image_->y0)
            throw std::runtime_error("JPEG 2000 文件头损坏");
        check_size(image_->x1 - image_->x0, image_->y1 - image_->y0);
        width = int(image_->x1 - image_->x0);
        height = int(image_->y1 - image_->y0);
        if (image_->numcomps < 1 || image_->numcomps > 4)
            throw std::runtime_error("JPEG 2000 通道布局暂不兼容");
        if (!opj_decode(codec.get(), stream.get(), image_.get()) || !opj_end_decompress(codec.get(), stream.get()))
            throw std::runtime_error("JPEG 2000 图像数据损坏");
        gray_ = image_->numcomps <= 2;
        if (image_->color_space == OPJ_CLRSPC_CMYK || image_->color_space == OPJ_CLRSPC_EYCC)
            throw std::runtime_error("JPEG 2000 色彩布局暂不兼容");
        for (OPJ_UINT32 i = 0; i < image_->numcomps; ++i) {
            const auto& comp = image_->comps[i];
            if (!comp.data || comp.prec < 1 || comp.prec > 31 || comp.dx == 0 || comp.dy == 0 ||
                comp.w == 0 || comp.h == 0)
                throw std::runtime_error("JPEG 2000 通道无效");
        }
        has_alpha = (image_->numcomps == (gray_ ? 2 : 4));
        color_.read(image_->icc_profile_buf, image_->icc_profile_len, gray_);
    }

    Pixel pixel(int x, int y) const {
        auto sample = [&](unsigned c) {
            const auto& p = image_->comps[c];
            const auto col = std::clamp((int64_t(image_->x0) + x) / p.dx - p.x0, int64_t(0), int64_t(p.w - 1));
            const auto row = std::clamp((int64_t(image_->y0) + y) / p.dy - p.y0, int64_t(0), int64_t(p.h - 1));
            const auto value = float(p.data[size_t(row) * p.w + size_t(col)]);
            const float scale = std::ldexp(1.f, int(p.prec));
            return (value + (p.sgnd ? scale / 2.f : 0.f)) / (scale - 1.f);
        };
        const float first = sample(0);
        Rgb rgb = gray_ ? Rgb{first, first, first} : Rgb{first, sample(1), sample(2)};
        if (image_->color_space == OPJ_CLRSPC_SYCC && !gray_) {
            const float cb = rgb[1] - .5f, cr = rgb[2] - .5f;
            rgb = {first + 1.402f * cr, first - .344136f * cb - .714136f * cr, first + 1.772f * cb};
        }
        return color_.pixel(rgb, has_alpha ? sample(image_->numcomps - 1u) : 1.f);
    }

    int width{}, height{};
    bool has_alpha{};
    static constexpr bool scene_referred = false;
private:
    std::unique_ptr<opj_image_t, decltype(&opj_image_destroy)> image_{nullptr, opj_image_destroy};
    bool gray_{};
    ColorTransform color_;
};

class JpegXlFrame {
public:
    explicit JpegXlFrame(const char* path) {
        std::ifstream file(path, std::ios::binary | std::ios::ate);
        const auto length = file.tellg();
        if (length <= 0 || length > 256 * 1024 * 1024LL)
            throw std::runtime_error("JPEG XL 文件大小无效");
        std::vector<uint8_t> bytes(static_cast<size_t>(length));
        if (!file.seekg(0).read(reinterpret_cast<char*>(bytes.data()), length))
            throw std::runtime_error("无法读取 JPEG XL");
        using Decoder = std::unique_ptr<JxlDecoder, decltype(&JxlDecoderDestroy)>;
        Decoder decoder(JxlDecoderCreate(nullptr), JxlDecoderDestroy);
        auto* dec = decoder.get();
        if (!dec || JxlDecoderSubscribeEvents(dec, JXL_DEC_BASIC_INFO | JXL_DEC_COLOR_ENCODING | JXL_DEC_FULL_IMAGE) != JXL_DEC_SUCCESS ||
            JxlDecoderSetUnpremultiplyAlpha(dec, JXL_TRUE) != JXL_DEC_SUCCESS ||
            JxlDecoderSetInput(dec, bytes.data(), bytes.size()) != JXL_DEC_SUCCESS)
            throw std::runtime_error("无法初始化 JPEG XL 解码器");
        JxlDecoderCloseInput(dec);
        for (;;) {
            switch (JxlDecoderProcessInput(dec)) {
                case JXL_DEC_BASIC_INFO: {
                    JxlBasicInfo info{};
                    if (JxlDecoderGetBasicInfo(dec, &info) != JXL_DEC_SUCCESS)
                        throw std::runtime_error("JPEG XL 文件头损坏");
                    check_size(info.xsize, info.ysize);
                    width = int(info.xsize);
                    height = int(info.ysize);
                    has_alpha = info.alpha_bits != 0;
                    gray_ = info.num_color_channels == 1;
                    break;
                }
                case JXL_DEC_COLOR_ENCODING: {
                    size_t size = 0;
                    if (JxlDecoderGetICCProfileSize(dec, JXL_COLOR_PROFILE_TARGET_DATA, &size) == JXL_DEC_SUCCESS &&
                        size > 0 && size <= 16 * 1024 * 1024) {
                        std::vector<uint8_t> icc(size);
                        if (JxlDecoderGetColorAsICCProfile(dec, JXL_COLOR_PROFILE_TARGET_DATA, icc.data(), size) == JXL_DEC_SUCCESS)
                            color_.read(icc.data(), icc.size(), gray_);
                    }
                    break;
                }
                case JXL_DEC_NEED_IMAGE_OUT_BUFFER: {
                    const JxlPixelFormat format{4, JXL_TYPE_UINT16, JXL_NATIVE_ENDIAN, 0};
                    size_t size = 0;
                    if (JxlDecoderImageOutBufferSize(dec, &format, &size) != JXL_DEC_SUCCESS ||
                        size != size_t(width) * height * 4 * sizeof(uint16_t))
                        throw std::runtime_error("JPEG XL 像素尺寸无效");
                    pixels_.resize(size / sizeof(uint16_t));
                    if (JxlDecoderSetImageOutBuffer(dec, &format, pixels_.data(), size) != JXL_DEC_SUCCESS)
                        throw std::runtime_error("无法分配 JPEG XL 像素");
                    break;
                }
                case JXL_DEC_FULL_IMAGE:
                    return;
                default:
                    throw std::runtime_error("JPEG XL 图像数据损坏或编码方式不兼容");
            }
        }
    }

    Pixel pixel(int x, int y) const {
        const auto* p = pixels_.data() + (size_t(y) * width + x) * 4;
        return color_.pixel({p[0] / 65535.f, p[1] / 65535.f, p[2] / 65535.f},
            has_alpha ? p[3] / 65535.f : 1.f);
    }
    int width{}, height{};
    bool has_alpha{};
    static constexpr bool scene_referred = false;

private:
    bool gray_{};
    std::vector<uint16_t> pixels_;
    ColorTransform color_;
};
} // namespace rawstudio
