#include <optional>
#include <jni.h>
#include <android/trace.h>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include "encode.hpp"
#include "native_tiles.hpp"
#include "legacy.hpp"
#include "modern.hpp"
#include <libraw/libraw.h>
#include "color.hpp"

namespace {
using namespace rawstudio;
constexpr int proxy_edge = 1400;

class RawFrame {
public:
    explicit RawFrame(const char* path, bool proxy, ExportControl* control = nullptr) {
        if (control) raw_.set_progress_handler([](void* data, LibRaw_progress, int, int) {
            return static_cast<ExportControl*>(data)->cancelled.load(std::memory_order_relaxed) ? 1 : 0;
        }, control);
        { const NativeTrace trace("qy.export.source_open"); check(raw_.open_file(path)); }
        const auto& image = raw_.imgdata;
        if (!image.idata.raw_count) throw std::runtime_error("无法识别或解码相机 RAW");
        check_size(image.sizes.raw_width, image.sizes.raw_height);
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
        { const NativeTrace trace("qy.export.raw_unpack"); check(raw_.unpack()); }
        { const NativeTrace trace("qy.export.raw_develop"); check(raw_.dcraw_process()); }
        if (control) raw_.set_progress_handler(nullptr, nullptr);
        auto& s = image.sizes;
        source_width_ = s.width;
        source_height_ = s.height;
        flip_ = s.flip;
        width = flip_ & 4 ? source_height_ : source_width_;
        height = flip_ & 4 ? source_width_ : source_height_;
        if (!image.image || width == 0 || height == 0)
            throw std::runtime_error("RAW 解码结果为空");
        channels_ = image.idata.colors;
        if (channels_ != 1 && channels_ != 3 && channels_ != 4)
            throw std::runtime_error("此相机 RAW 的通道布局暂不兼容");
        Matrix camera_to_srgb{};
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c)
                camera_to_srgb[r][c] = image.color.rgb_cam[r][c];
        const auto to_working = multiply(xyz_to_rec2020, srgb_to_xyz);
        camera_to_working_ = multiply(to_working, camera_to_srgb);
        fourth_ = multiply(to_working, Rgb{image.color.rgb_cam[0][3], image.color.rgb_cam[1][3], image.color.rgb_cam[2][3]});
    }

    Pixel pixel(int x, int y) const {
        if (flip_ & 4) std::swap(x, y);
        if (flip_ & 2) y = source_height_ - 1 - y;
        if (flip_ & 1) x = source_width_ - 1 - x;
        const auto& p = raw_.imgdata.image[size_t(y) * source_width_ + x];
        if (channels_ == 1) {
            const float value = p[0] / 65535.f;
            return {{value, value, value}};
        }
        auto rgb = multiply(camera_to_working_, Rgb{p[0] / 65535.f, p[1] / 65535.f, p[2] / 65535.f});
        if (channels_ == 4)
            for (int c = 0; c < 3; ++c) rgb[c] += fourth_[c] * p[3] / 65535.f;
        return {rgb};
    }

    const libraw_data_t& metadata() const { return raw_.imgdata; }
    int width{}, height{};
    static constexpr bool has_alpha = false;
    static constexpr bool scene_referred = true;

private:
    static void check(int status) {
        if (status != LIBRAW_SUCCESS) throw std::runtime_error(LibRaw::strerror(status));
    }
    LibRaw raw_;
    Matrix camera_to_working_{};
    Rgb fourth_{};
    int channels_{};
    int source_width_{}, source_height_{}, flip_{};
};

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
template<class Frame>
jobject make_proxy(JNIEnv* env, const Frame& frame, int edge = proxy_edge, const char* camera = "", float iso = 0.f) {
    const float step = std::max(1.f, std::max(frame.width, frame.height) / float(std::clamp(edge, 128, 2048)));
    const int width = std::max(1, int(std::lround(frame.width / step)));
    const int height = std::max(1, int(std::lround(frame.height / step)));
    std::vector<float> pixels(size_t(width) * height * 3);
    std::vector<float> alpha(frame.has_alpha ? size_t(width) * height : 0);
    for (int y = 0; y < height; ++y) {
        const int top = int(int64_t(y) * frame.height / height);
        const int bottom = int(int64_t(y + 1) * frame.height / height);
        for (int x = 0; x < width; ++x) {
            const int left = int(int64_t(x) * frame.width / width);
            const int right = int(int64_t(x + 1) * frame.width / width);
            Rgb sum{};
            float weight = 0.f;
            for (int sy = top; sy < bottom; ++sy)
                for (int sx = left; sx < right; ++sx) {
                    const auto p = frame.pixel(sx, sy);
                    weight += p.alpha;
                    for (int c = 0; c < 3; ++c) sum[c] += p.rgb[c] * p.alpha;
                }
            const size_t index = size_t(y) * width + x;
            if (weight > 0.f)
                for (int c = 0; c < 3; ++c) pixels[index * 3 + c] = sum[c] / weight;
            if (frame.has_alpha) alpha[index] = weight / float((right - left) * (bottom - top));
        }
    }
    auto data = env->NewFloatArray(jsize(pixels.size()));
    if (!data) return nullptr;
    env->SetFloatArrayRegion(data, 0, jsize(pixels.size()), pixels.data());
    jfloatArray opacity = nullptr;
    if (frame.has_alpha) {
        opacity = env->NewFloatArray(jsize(alpha.size()));
        if (!opacity) return nullptr;
        env->SetFloatArrayRegion(opacity, 0, jsize(alpha.size()), alpha.data());
    }
    const auto cls = env->FindClass("studio/qingying/raw/Proxy");
    const auto ctor = env->GetMethodID(cls, "<init>", "(II[FLjava/lang/String;F[FZ)V");
    return env->NewObject(cls, ctor, width, height, data, env->NewStringUTF(camera), iso, opacity, jboolean(frame.scene_referred));
}

std::vector<float> copy_floats(JNIEnv* env, jfloatArray input) {
    if (!input) return {};
    std::vector<float> result(env->GetArrayLength(input));
    if (!result.empty()) env->GetFloatArrayRegion(input,0,jsize(result.size()),result.data());
    return result;
}

struct PreviewFrame {
    std::vector<float> rgb, opacity;
    int width, height;
    bool scene_referred, has_alpha;
    Pixel pixel(int x, int y) const {
        const size_t index = size_t(y)*width+x;
        return {{rgb[index*3],rgb[index*3+1],rgb[index*3+2]},has_alpha?opacity[index]:1.f};
    }
};

template<class Image>
jintArray encode_frame(JNIEnv* env, const Image& image, const char* path, int fd, int codec, int quality, int workers, ExportControl* control) {
    const NativeTrace trace("qy.export.encoder");
    ExportRowTimings timings;
    if (control) {
        control->total.store(image.crop.h);
        control->phase.store(1);
    }
    bool ok = false;
    if (codec == 2) {
        ok = write_tiff(image, path, fd, timings, workers, control);
    } else {
        using File = std::unique_ptr<FILE, decltype(&fclose)>;
        File out(nullptr, fclose);
        if (fd < 0) out.reset(std::fopen(path, "wb"));
        else {
            const int writer = dup(fd);
            if (writer >= 0) {
                out.reset(fdopen(writer, "wb"));
                if (!out) close(writer);
            }
        }
        if (!out) throw std::runtime_error("无法创建导出文件");
        ok = codec == 0 ? write_jpeg(image, out.get(), quality, timings, workers, control)
            : write_png(image, out.get(), timings, workers, control);
        const NativeTrace write("qy.export.write_close");
        ok = (std::fclose(out.release()) == 0) && ok;
    }
    if (!ok) throw std::runtime_error("导出文件写入失败");
    const jint dimensions[]{image.crop.w, image.crop.h};
    const auto result = env->NewIntArray(2);
    if (result) env->SetIntArrayRegion(result, 0, 2, dimensions);
    return result;
}
template<class Frame>
jintArray export_frame(JNIEnv* env, const Frame& frame, const char* path, int fd, const Parameters& edits,
                       int codec, int quality, jobject builder, int workers, ExportControl* control) {
    const auto image = [&] {
        const NativeTrace trace("qy.export.base_prepare");
        return OutputImage<Frame>(frame, edits, false, true);
    }();
    if (builder) {
        const auto layout = [&] {
            const NativeTrace trace("qy.export.watermark_layout");
            const auto type = env->GetObjectClass(builder);
            const auto make = env->GetMethodID(type, "build", "(II)Landroid/graphics/Bitmap;");
            const auto packet = env->GetMethodID(type, "packet", "()[F");
            if (!make || !packet) throw std::runtime_error("无法创建水印");
            const auto stamp = env->CallObjectMethod(builder, make, image.crop.w, image.crop.h);
            if (env->ExceptionCheck()) throw std::runtime_error("无法创建水印");
            const auto coordinates = static_cast<jfloatArray>(env->CallObjectMethod(builder, packet));
            if (env->ExceptionCheck()) throw std::runtime_error("无法读取水印布局");
            return std::pair{stamp, copy_floats(env, coordinates)};
        }();
        const auto& coordinates = layout.second;
        if (coordinates.size() != 9 || coordinates[7] <= 0.f || coordinates[8] <= 0.f ||
            std::any_of(coordinates.begin(), coordinates.end(), [](float x) { return !std::isfinite(x); }) ||
            coordinates[0] < 0.f || coordinates[0] > .15f || coordinates[1] < 0.f || coordinates[1] > .6f)
            throw std::runtime_error("水印布局无效");
        const BitmapFrame stamp(env, layout.first);
        return encode_frame(env, WatermarkedImage(image, WatermarkInput{stamp, coordinates}), path, fd, codec, quality, workers, control);
    }
    return encode_frame(env, image, path, fd, codec, quality, workers, control);
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_studio_qingying_raw_NativeRaw_isRaw(JNIEnv* env, jobject, jstring path) {
    return guarded<jboolean>(env, [&] {
        const Utf input(env, path);
        LibRaw decoder;
        const int status = decoder.open_file(input.get());
        return jboolean(status == LIBRAW_SUCCESS && decoder.imgdata.idata.raw_count);
    });
}

extern "C" JNIEXPORT jobject JNICALL
Java_studio_qingying_raw_NativeRaw_decode(JNIEnv* env, jobject, jstring path, jint edge) {
    return guarded<jobject>(env, [&] {
        const Utf input(env, path);
        const RawFrame frame(input.get(), true);
        const auto& meta = frame.metadata();
        const std::string camera = std::string(meta.idata.make) + " " + meta.idata.model;
        return make_proxy(env, frame, edge, camera.c_str(), meta.other.iso_speed);
    });
}

extern "C" JNIEXPORT jobject JNICALL
Java_studio_qingying_raw_NativeRaw_rasterPreview(JNIEnv* env, jobject, jobject bitmap, jint edge) {
    return guarded<jobject>(env, [&] { return make_proxy(env, BitmapFrame(env, bitmap), edge); });
}

extern "C" JNIEXPORT jobject JNICALL
Java_studio_qingying_raw_NativeRaw_filePreview(JNIEnv* env, jobject, jstring path, jint kind, jint edge) {
    return guarded<jobject>(env, [&] {
        const Utf input(env, path);
        switch (kind) {
            case 2: return make_proxy(env, TiffFrame(input.get()), edge);
            case 3: return make_proxy(env, LegacyFrame(input.get()), edge);
            case 4:
            case 5: return make_proxy(env, Jpeg2000Frame(input.get(), kind == 5), edge);
            case 6: return make_proxy(env, JpegXlFrame(input.get()), edge);
            default: throw std::runtime_error("未知的照片格式");
        }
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
        jfloat ev, jfloat warmth, jfloat tint, jfloat contrast, jfloat shadows, jfloat highlights,
        jfloatArray alpha, jboolean scene_referred) {
    return guarded<jintArray>(env, [&]() -> jintArray {
        const int count = env->GetArrayLength(data) / 3;
        std::vector<jint> pixels(count);
        const auto matrix = display_matrix(ev, warmth, tint);
        std::vector<jfloat> opacity(alpha ? count : 0);
        if (alpha) {
            if (env->GetArrayLength(alpha) != count) throw std::runtime_error("照片透明度尺寸无效");
            env->GetFloatArrayRegion(alpha, 0, count, opacity.data());
        }
        auto* samples = env->GetFloatArrayElements(data, nullptr);
        if (!samples) return nullptr;
        for (int i = 0; i < count; ++i) {
            Rgb v{samples[i * 3], samples[i * 3 + 1], samples[i * 3 + 2]};
            v = display_linear(multiply(matrix, v), contrast, shadows, highlights, scene_referred);
            if (alpha) v = preview_over_white(v, opacity[i]);
            pixels[i] = static_cast<jint>(0xff000000u | (encode(v[0]) << 16) | (encode(v[1]) << 8) | encode(v[2]));
        }
        env->ReleaseFloatArrayElements(data, samples, JNI_ABORT);
        const auto output = env->NewIntArray(count);
        if (output) env->SetIntArrayRegion(output, 0, count, pixels.data());
        return output;
    });
}

extern "C" JNIEXPORT jintArray JNICALL
Java_studio_qingying_raw_NativeRaw_exportPhoto(JNIEnv* env, jobject, jstring path, jobject bitmap,
        jint kind, jstring destination, jint codec, jfloat ev, jfloat warmth, jfloat tint,
        jfloat contrast, jfloat shadows, jfloat highlights, jint crop, jint quality, jfloatArray pro, jint destination_space,
        jobject watermark, jint workers, jlong task, jint raster_fd, jint output_fd) {
    return guarded<jintArray>(env, [&] {
        const Utf input(env, path);
        const Utf output(env, destination);
        const Parameters edits{ev, warmth, tint, contrast, shadows, highlights, crop, copy_floats(env,pro),
            std::clamp(int(destination_space),0,2)};
        if (codec < 0 || codec > 2) throw std::runtime_error("未知的导出格式");
        auto* control = reinterpret_cast<ExportControl*>(task);
        const int parallel = std::clamp(int(workers), 0, 4);
        if (raster_fd >= 0) {
            std::optional<MappedTileRaster> mapped;
            try {
                const NativeTrace trace("qy.export.full_source_map");
                const std::string descriptor = "/proc/self/fd/" + std::to_string(raster_fd);
                mapped.emplace(descriptor.c_str());
                if (mapped->scene_referred != (kind == 0)) mapped.reset();
            } catch (const std::runtime_error&) {
                mapped.reset();
            }
            if (mapped) {
                return export_frame(env, *mapped, output.get(), output_fd, edits, codec, quality, watermark, parallel, control);
            }
            return env->NewIntArray(0);
        }
        switch (kind) {
            case 0: return export_frame(env, RawFrame(input.get(), false, control), output.get(), output_fd, edits, codec, quality, watermark, parallel, control);
            case 1: return export_frame(env, BitmapFrame(env, bitmap), output.get(), output_fd, edits, codec, quality, watermark, parallel, control);
            case 2: return export_frame(env, TiffFrame(input.get()), output.get(), output_fd, edits, codec, quality, watermark, 0, control);
            case 3: return export_frame(env, LegacyFrame(input.get()), output.get(), output_fd, edits, codec, quality, watermark, 0, control);
            case 4:
            case 5: return export_frame(env, Jpeg2000Frame(input.get(), kind == 5), output.get(), output_fd, edits, codec, quality, watermark, 0, control);
            case 6: return export_frame(env, JpegXlFrame(input.get()), output.get(), output_fd, edits, codec, quality, watermark, 0, control);
            default: throw std::runtime_error("未知的源照片格式");
        }
    });
}


extern "C" JNIEXPORT jlong JNICALL
Java_studio_qingying_raw_NativeRaw_createExportTask(JNIEnv* env, jobject) {
    return guarded<jlong>(env, [] { return reinterpret_cast<jlong>(new ExportControl); });
}

extern "C" JNIEXPORT void JNICALL
Java_studio_qingying_raw_NativeRaw_cancelExportTask(JNIEnv*, jobject, jlong task) {
    reinterpret_cast<ExportControl*>(task)->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_studio_qingying_raw_NativeRaw_closeExportTask(JNIEnv*, jobject, jlong task) {
    delete reinterpret_cast<ExportControl*>(task);
}

extern "C" JNIEXPORT jint JNICALL
Java_studio_qingying_raw_NativeRaw_exportProgress(JNIEnv*, jobject, jlong task) {
    const auto& control = *reinterpret_cast<ExportControl*>(task);
    if (control.phase.load() == 0) return -1;
    return jint(100LL * control.completed.load() / std::max(1, control.total.load()));
}

extern "C" JNIEXPORT jlong JNICALL
Java_studio_qingying_raw_NativeRaw_createPreviewSource(JNIEnv* env, jobject, jfloatArray rgb, jfloatArray alpha,
        jint width, jint height, jboolean scene_referred) {
    return guarded<jlong>(env, [&] {
        check_size(width, height);
        auto frame = std::make_unique<PreviewFrame>(PreviewFrame{copy_floats(env,rgb),copy_floats(env,alpha),
            width,height,bool(scene_referred),alpha!=nullptr});
        if (frame->rgb.size()!=size_t(width)*height*3 || (alpha && frame->opacity.size()!=size_t(width)*height))
            throw std::runtime_error("预览输入尺寸无效");
        return reinterpret_cast<jlong>(frame.release());
    });
}

extern "C" JNIEXPORT void JNICALL
Java_studio_qingying_raw_NativeRaw_closePreviewSource(JNIEnv*, jobject, jlong source) {
    delete reinterpret_cast<PreviewFrame*>(source);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_studio_qingying_raw_NativeRaw_renderProfessional(JNIEnv* env, jobject, jfloatArray rgb, jfloatArray alpha,
        jint width, jint height, jboolean scene_referred, jfloat ev, jfloat warmth, jfloat tint,
        jfloat contrast, jfloat shadows, jfloat highlights, jint crop, jfloatArray pro, jobject signal, jint edge, jboolean overlay_only, jlong source) {
    return guarded<jintArray>(env,[&]() -> jintArray {
        const auto is_cancelled = signal ? env->GetMethodID(env->GetObjectClass(signal), "isCanceled", "()Z") : nullptr;
        const auto cancelled = [&] { return is_cancelled && env->CallBooleanMethod(signal, is_cancelled); };
        if (cancelled()) return nullptr;
        check_size(width,height);
        std::optional<PreviewFrame> temporary;
        if (!source) temporary.emplace(PreviewFrame{copy_floats(env,rgb),copy_floats(env,alpha),width,height,
            bool(scene_referred),alpha!=nullptr});
        const auto& frame = source ? *reinterpret_cast<const PreviewFrame*>(source) : *temporary;
        if (frame.width != width || frame.height != height ||
            frame.rgb.size()!=size_t(width)*height*3 || (alpha && frame.opacity.size()!=size_t(width)*height))
            throw std::runtime_error("预览输入尺寸无效");
        Parameters edits{ev,warmth,tint,contrast,shadows,highlights,crop,copy_floats(env,pro)};
        const NativeTrace trace(overlay_only ? "qy.mask_coverage" : "qy.stage_compute");
        const OutputImage<PreviewFrame> output(frame,edits,true);
        const auto& area=output.crop;
        const float scale=std::min(1.f,float(std::clamp(edge, 1, 2048))/std::max(area.w,area.h));
        const int w=std::max(1,int(std::lround(area.w*scale)));
        const int h=std::max(1,int(std::lround(area.h*scale)));
        std::vector<jint> pixels(size_t(w)*h+2);
        pixels[0]=w; pixels[1]=h;
        for (int y=0;y<h;++y) {
            if (y % 8 == 0 && cancelled()) return nullptr;
            for (int x=0;x<w;++x) {
                const int sx = (2*x+1)*area.w/(2*w), sy = (2*y+1)*area.h/(2*h);
                if (overlay_only) {
                    const auto opacity = uint32_t(std::lround(output.overlay_coverage(sx, sy) * .48f * 255.f));
                    pixels[2+size_t(y)*w+x] = static_cast<jint>((opacity << 24) | 0x00ff0000u);
                } else {
                    const auto p = output.pixel(sx, sy);
                    const auto v = preview_over_white(p.rgb, p.alpha);
                    pixels[2+size_t(y)*w+x] = static_cast<jint>(0xff000000u | (encode(v[0]) << 16) | (encode(v[1]) << 8) | encode(v[2]));
                }
            }
        }
        if (cancelled()) return nullptr;
        const auto a=env->NewIntArray(jsize(pixels.size()));
        if(a) env->SetIntArrayRegion(a,0,jsize(pixels.size()),pixels.data());
        return a;
    });
}


extern "C" JNIEXPORT void JNICALL
Java_studio_qingying_raw_NativeRaw_buildTileStore(JNIEnv* env, jobject, jstring source, jobject bitmap,
        jint kind, jstring destination, jobject signal) {
    guarded<jboolean>(env, [&] {
        const NativeTrace trace("qy.tile.full_develop");
        const Utf input(env, source), output(env, destination);
        const auto is_cancelled = env->GetMethodID(env->GetObjectClass(signal), "isCanceled", "()Z");
        const auto cancelled = [&] { return env->CallBooleanMethod(signal, is_cancelled); };
        if (cancelled()) return jboolean(false);
        const auto write = [&](const auto& frame) { write_tile_raster(frame, output.get(), cancelled); };
        switch (kind) {
            case 0: write(RawFrame(input.get(), false)); break;
            case 1: write(BitmapFrame(env, bitmap)); break;
            case 2: write(TiffFrame(input.get())); break;
            case 3: write(LegacyFrame(input.get())); break;
            case 4: case 5: write(Jpeg2000Frame(input.get(), kind == 5)); break;
            case 6: write(JpegXlFrame(input.get())); break;
            default: throw std::runtime_error("原图格式不可用于分块预览");
        }
        return jboolean(true);
    });
}

extern "C" JNIEXPORT jlong JNICALL
Java_studio_qingying_raw_NativeRaw_openTileRaster(JNIEnv* env, jobject, jstring path) {
    return guarded<jlong>(env, [&] {
        const NativeTrace trace("qy.tile.source_map");
        const Utf input(env, path);
        return reinterpret_cast<jlong>(new MappedTileRaster(input.get()));
    });
}

extern "C" JNIEXPORT void JNICALL
Java_studio_qingying_raw_NativeRaw_closeTileRaster(JNIEnv*, jobject, jlong source) {
    delete reinterpret_cast<MappedTileRaster*>(source);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_studio_qingying_raw_NativeRaw_renderTile(JNIEnv* env, jobject, jlong source, jobject bitmap, jobject target,
        jint left, jint top, jint width, jint height, jint crop, jfloatArray basic, jfloatArray pro,
        jobject signal) {
    return guarded<jboolean>(env, [&] {
        const NativeTrace trace("qy.tile.develop");
        const auto is_cancelled = env->GetMethodID(env->GetObjectClass(signal), "isCanceled", "()Z");
        const auto cancelled = [&] { return env->CallBooleanMethod(signal, is_cancelled); };
        const auto values = copy_floats(env, basic);
        if (values.size() != 6 || width <= 0 || width > 512 || height <= 0 || height > 512)
            throw std::runtime_error("无效的原图分块尺寸或参数");
        AndroidBitmapInfo info{};
        if (AndroidBitmap_getInfo(env, target, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || int(info.width) != width || int(info.height) != height)
            throw std::runtime_error("无效的分块输出缓冲");
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, target, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("无法锁定分块输出缓冲");
        const auto unlock = [&](void*) { AndroidBitmap_unlockPixels(env, target); };
        const std::unique_ptr<void, decltype(unlock)> destination(pixels, unlock);
        const Parameters edits{values[0],values[1],values[2],values[3],values[4],values[5],crop,copy_floats(env,pro)};
        const auto render = [&](const auto& frame) {
            const OutputImage output(frame, edits, false);
            if (left < 0 || top < 0 || left > output.crop.w - width || top > output.crop.h - height)
                throw std::runtime_error("原图分块超出照片边界");
            for (int y = 0; y < height; ++y) {
                if ((y & 15) == 0 && cancelled()) return false;
                auto* row = static_cast<uint8_t*>(pixels) + size_t(y) * info.stride;
                for (int x = 0; x < width; ++x) {
                    const auto px = output.pixel(left + x, top + y);
                    const auto rgb = preview_over_white(px.rgb, px.alpha);
                    for (int c = 0; c < 3; ++c) row[4 * x + c] = uint8_t(encode(rgb[c]));
                    row[4 * x + 3] = 255;
                }
            }
            return !cancelled();
        };
        if (bitmap) return jboolean(render(BitmapFrame(env, bitmap)));
        if (!source) throw std::runtime_error("原图分块源已关闭");
        return jboolean(render(*reinterpret_cast<const MappedTileRaster*>(source)));
    });
}
