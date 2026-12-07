#include <jni.h>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include <setjmp.h>
#include <jpeglib.h>
#include <libraw/libraw.h>
#include "color.hpp"

namespace {
using namespace rawstudio;
constexpr int proxy_edge = 1400;

struct Crop { int x, y, w, h; };

class RawFrame {
public:
    explicit RawFrame(const char* path, bool proxy) {
        check(raw_.open_file(path));
        const auto& image = raw_.imgdata;
        if (!image.idata.filters || image.idata.colors != 3)
            throw std::runtime_error("需要三通道 CFA RAW 文件");
        const size_t pixels = size_t(image.sizes.raw_width) * image.sizes.raw_height;
        if (pixels > 45000000) throw std::runtime_error("此研究版本最多处理 4500 万原始像素");
        auto& params = raw_.imgdata.params;
        params.use_camera_wb = 1;
        params.use_auto_wb = 0;
        params.output_color = 0; // Demosaiced camera RGB for our FP32 matrix.
        params.highlight = 2;
        params.half_size = proxy ? 1 : 0;
        params.user_qual = 3;
        params.no_auto_bright = 1;
        const auto& full = image.sizes;
        const auto& inset = full.raw_inset_crops[0];
        if (inset.cwidth > 0 && inset.cheight > 0
                && inset.cwidth <= full.width && inset.cheight <= full.height) {
            const int extra_x = full.width - inset.cwidth;
            const int extra_y = full.height - inset.cheight;
            const int left = inset.cleft == 0xffff ? extra_x / 2 : int(inset.cleft) - full.left_margin;
            const int top = inset.ctop == 0xffff ? extra_y / 2 : int(inset.ctop) - full.top_margin;
            params.cropbox[0] = std::clamp(left, 0, extra_x);
            params.cropbox[1] = std::clamp(top, 0, extra_y);
            params.cropbox[2] = inset.cwidth;
            params.cropbox[3] = inset.cheight;
        }
        check(raw_.unpack());
        check(raw_.dcraw_process());
        auto& s = image.sizes;
        stride_ = s.iwidth;
        source_width_ = s.width;
        source_height_ = s.height;
        flip_ = s.flip;
        width = flip_ & 4 ? source_height_ : source_width_;
        height = flip_ & 4 ? source_width_ : source_height_;
        if (!image.image || width == 0 || height == 0)
            throw std::runtime_error("RAW 解码结果为空");
        Matrix camera_to_srgb{};
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c)
                camera_to_srgb[r][c] = image.color.rgb_cam[r][c];
        camera_to_working_ = multiply(multiply(xyz_to_rec2020, srgb_to_xyz), camera_to_srgb);
    }

    Rgb pixel(int x, int y) const {
        if (flip_ & 4) std::swap(x, y);
        if (flip_ & 2) y = source_height_ - 1 - y;
        if (flip_ & 1) x = source_width_ - 1 - x;
        const auto& p = raw_.imgdata.image[size_t(y) * stride_ + x];
        return multiply(camera_to_working_, Rgb{p[0] / 65535.f, p[1] / 65535.f, p[2] / 65535.f});
    }

    const libraw_data_t& metadata() const { return raw_.imgdata; }
    int width{}, height{};

private:
    static void check(int status) {
        if (status != LIBRAW_SUCCESS) throw std::runtime_error(LibRaw::strerror(status));
    }
    LibRaw raw_;
    Matrix camera_to_working_{};
    int stride_{}, source_width_{}, source_height_{}, flip_{};
};

struct Parameters {
    float ev, warmth, tint, contrast, shadows, highlights;
    int crop;
};

Crop centered_crop(int w, int h, int mode) {
    const float ratio = mode == 1 ? 1.f : mode == 2 ? 4.f / 5.f : mode == 3 ? 16.f / 9.f : 0.f;
    const int cw = ratio > 0 ? std::min(w, std::max(1, int(std::lround(h * ratio)))) : w;
    const int ch = ratio > 0 ? std::min(h, std::max(1, int(std::lround(w / ratio)))) : h;
    return {(w - cw) / 2, (h - ch) / 2, cw, ch};
}

struct JpegError { jpeg_error_mgr base; jmp_buf jump; };
void jpeg_failure(j_common_ptr c) {
    longjmp(reinterpret_cast<JpegError*>(c->err)->jump, 1);
}

bool write_jpeg(const RawFrame& frame, FILE* file, const Parameters& p, int quality) {
    const auto crop = centered_crop(frame.width, frame.height, p.crop);
    const auto m = display_matrix(p.ev, p.warmth, p.tint);
    std::vector<JSAMPLE> pixels(size_t(crop.w) * 3);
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
    while (codec->next_scanline < codec->image_height) {
        const int y = crop.y + int(codec->next_scanline);
        for (int x = 0; x < crop.w; ++x) {
            auto rgb = display_linear(multiply(m, frame.pixel(crop.x + x, y)), p.contrast, p.shadows, p.highlights);
            for (int c = 0; c < 3; ++c) pixels[3 * x + c] = encode(rgb[c]);
        }
        JSAMPROW row = pixels.data();
        jpeg_write_scanlines(codec.get(), &row, 1);
    }
    jpeg_finish_compress(codec.get());
    jpeg_destroy_compress(codec.get());
    return !std::ferror(file);
}

class Utf {
public:
    Utf(JNIEnv* env, jstring value) : env_(env), value_(value), data_(env->GetStringUTFChars(value, nullptr)) {
        if (!data_) throw std::runtime_error("无法读取文件路径");
    }
    ~Utf() { env_->ReleaseStringUTFChars(value_, data_); }
    const char* get() const { return data_; }
private:
    JNIEnv* env_;
    jstring value_;
    const char* data_;
};

template<class T, class Fn>
T guarded(JNIEnv* env, Fn work) {
    try {
        return work();
    } catch (const std::exception& e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), e.what());
        return T{};
    }
}
} // namespace

extern "C" JNIEXPORT jobject JNICALL
Java_studio_qingying_raw_NativeRaw_decode(JNIEnv* env, jobject, jstring path) {
    return guarded<jobject>(env, [&]() -> jobject {
        const Utf input(env, path);
        const RawFrame frame(input.get(), true);
        const float step = std::max(1.f, std::max(frame.width, frame.height) / float(proxy_edge));
        const int width = std::max(1, int(std::lround(frame.width / step)));
        const int height = std::max(1, int(std::lround(frame.height / step)));
        std::vector<float> pixels(size_t(width) * height * 3);
        for (int y = 0; y < height; ++y) {
            const int top = y * frame.height / height;
            const int bottom = (y + 1) * frame.height / height;
            for (int x = 0; x < width; ++x) {
                const int left = x * frame.width / width;
                const int right = (x + 1) * frame.width / width;
                Rgb sum{};
                for (int sy = top; sy < bottom; ++sy)
                    for (int sx = left; sx < right; ++sx) {
                        const auto rgb = frame.pixel(sx, sy);
                        for (int c = 0; c < 3; ++c) sum[c] += rgb[c];
                    }
                const float count = float((right - left) * (bottom - top));
                for (int c = 0; c < 3; ++c) pixels[(size_t(y) * width + x) * 3 + c] = sum[c] / count;
            }
        }
        jfloatArray data = env->NewFloatArray(jsize(pixels.size()));
        if (!data) return nullptr;
        env->SetFloatArrayRegion(data, 0, jsize(pixels.size()), pixels.data());
        const auto& meta = frame.metadata();
        const std::string camera = std::string(meta.idata.make) + " " + meta.idata.model;
        const auto cls = env->FindClass("studio/qingying/raw/Proxy");
        const auto ctor = env->GetMethodID(cls, "<init>", "(II[FLjava/lang/String;F)V");
        return env->NewObject(cls, ctor, width, height, data, env->NewStringUTF(camera.c_str()), meta.other.iso_speed);
    });
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_studio_qingying_raw_NativeRaw_matrix(JNIEnv* env, jobject, jfloat ev, jfloat warmth, jfloat tint) {
    const auto matrix = display_matrix(ev, warmth, tint);
    const auto output = env->NewFloatArray(9);
    if (output) for (int r = 0; r < 3; ++r) env->SetFloatArrayRegion(output, 3 * r, 3, matrix[r].data());
    return output;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_studio_qingying_raw_NativeRaw_renderCpu(JNIEnv* env, jobject, jfloatArray data,
        jfloat ev, jfloat warmth, jfloat tint, jfloat contrast, jfloat shadows, jfloat highlights) {
    return guarded<jintArray>(env, [&]() -> jintArray {
        const int count = env->GetArrayLength(data) / 3;
        std::vector<jint> pixels(count);
        const auto matrix = display_matrix(ev, warmth, tint);
        auto* samples = env->GetFloatArrayElements(data, nullptr);
        if (!samples) return nullptr;
        for (int i = 0; i < count; ++i) {
            Rgb v{samples[i * 3], samples[i * 3 + 1], samples[i * 3 + 2]};
            v = display_linear(multiply(matrix, v), contrast, shadows, highlights);
            pixels[i] = static_cast<jint>(0xff000000u | (encode(v[0]) << 16) | (encode(v[1]) << 8) | encode(v[2]));
        }
        env->ReleaseFloatArrayElements(data, samples, JNI_ABORT);
        const auto output = env->NewIntArray(count);
        if (output) env->SetIntArrayRegion(output, 0, count, pixels.data());
        return output;
    });
}

extern "C" JNIEXPORT jintArray JNICALL
Java_studio_qingying_raw_NativeRaw_exportJpeg(JNIEnv* env, jobject, jstring path, jstring destination,
        jfloat ev, jfloat warmth, jfloat tint, jfloat contrast, jfloat shadows, jfloat highlights, jint crop, jint quality) {
    return guarded<jintArray>(env, [&]() -> jintArray {
        const Utf input(env, path);
        const Utf output(env, destination);
        const RawFrame frame(input.get(), false);
        using File = std::unique_ptr<FILE, decltype(&fclose)>;
        File file(std::fopen(output.get(), "wb"), fclose);
        if (!file) throw std::runtime_error("无法创建 JPEG");
        if (!write_jpeg(frame, file.get(), {ev, warmth, tint, contrast, shadows, highlights, crop}, quality)
                || std::fflush(file.get()) != 0) throw std::runtime_error("JPEG 写入失败");
        const auto area = centered_crop(frame.width, frame.height, crop);
        const jint dimensions[]{area.w, area.h};
        const auto result = env->NewIntArray(2);
        if (result) env->SetIntArrayRegion(result, 0, 2, dimensions);
        return result;
    });
}
