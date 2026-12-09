#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <array>
#include <cstdint>

extern "C" JNIEXPORT jlong JNICALL
Java_studio_qingying_raw_NativeRaw_nextLabFrame(JNIEnv*, jobject, jlong display, jlong surface) {
    static const auto next = reinterpret_cast<PFNEGLGETNEXTFRAMEIDANDROIDPROC>(
        eglGetProcAddress("eglGetNextFrameIdANDROID"));
    EGLuint64KHR id = 0;
    if (!next || !next(reinterpret_cast<EGLDisplay>(intptr_t(display)),
                       reinterpret_cast<EGLSurface>(intptr_t(surface)), &id)) return -1;
    return static_cast<jlong>(id);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_studio_qingying_raw_NativeRaw_labFrameTimes(JNIEnv* env, jobject, jlong display, jlong surface, jlong frame) {
    static const auto available = reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC>(
        eglGetProcAddress("eglGetFrameTimestampSupportedANDROID"));
    static const auto get = reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSANDROIDPROC>(
        eglGetProcAddress("eglGetFrameTimestampsANDROID"));
    const auto dpy = reinterpret_cast<EGLDisplay>(intptr_t(display));
    const auto win = reinterpret_cast<EGLSurface>(intptr_t(surface));
    const std::array<EGLint, 3> names{EGL_RENDERING_COMPLETE_TIME_ANDROID,
        EGL_COMPOSITION_LATCH_TIME_ANDROID, EGL_DISPLAY_PRESENT_TIME_ANDROID};
    std::array<jlong, 3> times{-1, -1, -1};
    if (available && get) {
        for (size_t i = 0; i < names.size(); ++i) {
            EGLnsecsANDROID value = EGL_TIMESTAMP_INVALID_ANDROID;
            if (available(dpy, win, names[i]) &&
                get(dpy, win, EGLuint64KHR(frame), 1, &names[i], &value)) times[i] = jlong(value);
        }
    }
    const auto output = env->NewLongArray(times.size());
    if (output) env->SetLongArrayRegion(output, 0, times.size(), times.data());
    return output;
}
