#pragma once
#include <algorithm>
#include <array>
#include <cmath>

namespace rawstudio {
using Rgb = std::array<float, 3>;
using Matrix = std::array<Rgb, 3>;

inline Rgb multiply(const Matrix& m, const Rgb& v) {
    Rgb out{};
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c) out[r] += m[r][c] * v[c];
    return out;
}
inline Matrix multiply(const Matrix& a, const Matrix& b) {
    Matrix out{};
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c)
            for (int k = 0; k < 3; ++k) out[r][c] += a[r][k] * b[k][c];
    return out;
}

inline constexpr Matrix srgb_to_xyz{{
    {0.4123908f, 0.3575843f, 0.1804808f},
    {0.2126390f, 0.7151687f, 0.0721923f},
    {0.0193308f, 0.1191948f, 0.9505322f}
}};
inline constexpr Matrix xyz_to_srgb{{
    {3.2409699f, -1.5373832f, -0.4986108f},
    {-0.9692436f, 1.8759675f, 0.0415551f},
    {0.0556301f, -0.2039770f, 1.0569715f}
}};
inline constexpr Matrix rec2020_to_xyz{{
    {0.6369580f, 0.1446169f, 0.1688810f},
    {0.2627002f, 0.6779981f, 0.0593017f},
    {0.f, 0.0280727f, 1.0609851f}
}};
inline constexpr Matrix xyz_to_rec2020{{
    {1.7166512f, -0.3556708f, -0.2533663f},
    {-0.6666844f, 1.6164812f, 0.0157685f},
    {0.0176399f, -0.0427706f, 0.9421031f}
}};
inline constexpr Matrix bradford{{
    {0.8951f, 0.2664f, -0.1614f}, {-0.7502f, 1.7135f, 0.0367f},
    {0.0389f, -0.0685f, 1.0296f}
}};
inline constexpr Matrix inverse_bradford{{
    {0.9869929f, -0.1470543f, 0.1599627f}, {0.4323053f, 0.5183603f, 0.0492912f},
    {-0.0085287f, 0.0400428f, 0.9684867f}
}};

inline Matrix display_matrix(float ev, float warmth, float tint) {
    const float exposure = std::exp2(ev);
    Matrix gains{{
        {std::exp2(0.24f * warmth + 0.06f * tint), 0, 0},
        {0, std::exp2(-0.12f * tint), 0},
        {0, 0, std::exp2(-0.56f * warmth + 0.13f * tint)}
    }};
    auto m = multiply(xyz_to_srgb, multiply(inverse_bradford, multiply(gains,
             multiply(bradford, rec2020_to_xyz))));
    for (auto& row : m) for (auto& value : row) value *= exposure;
    return m;
}

inline Rgb display_linear_with_exponent(Rgb rgb, float exponent, float shadows, float highlights,
                                        bool scene_referred, bool limit_gamut) {
    const float y = rgb[0] * 0.212639f + rgb[1] * 0.715169f + rgb[2] * 0.072192f;
    if (y <= 1e-7f) return {};
    const float low = 1.f / (1.f + 8.f * y);
    const float high = y / (y + 0.45f);
    const float adjusted = y * std::exp2(shadows * low + highlights * high);
    const float shaped = 0.18f * std::pow(adjusted / 0.18f, exponent);
    const float d = shaped - 0.65f;
    const float mapped = !scene_referred ? std::min(shaped, 1.f)
        : d <= 0.f ? shaped : 0.65f + 0.35f * d / (0.35f + d);
    for (auto& v : rgb) v = v * (mapped / y);
    if (!limit_gamut) return rgb;
    const float low_channel = std::min({rgb[0], rgb[1], rgb[2]});
    const float high_channel = std::max({rgb[0], rgb[1], rgb[2]});
    float chroma = 1.f;
    if (low_channel < 0.f) chroma = std::min(chroma, mapped / (mapped - low_channel));
    if (high_channel > 1.f) chroma = std::min(chroma, (1.f - mapped) / (high_channel - mapped));
    for (auto& v : rgb) v = mapped + (v - mapped) * chroma;
    return rgb;
}

inline Rgb display_linear(Rgb rgb, float contrast, float shadows, float highlights,
                          bool scene_referred = true, bool limit_gamut = true) {
    return display_linear_with_exponent(rgb, std::exp2(0.55f * contrast), shadows, highlights, scene_referred, limit_gamut);
}

inline float encode_srgb(float v) {
    v = std::clamp(v, 0.f, 1.f);
    return v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.f / 2.4f) - 0.055f;
}

inline unsigned char encode(float v) {
    return static_cast<unsigned char>(encode_srgb(v) * 255.f + 0.5f);
}
} // namespace rawstudio
