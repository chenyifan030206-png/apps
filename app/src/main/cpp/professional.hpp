#pragma once
#include "raster.hpp"
#include <cstdint>
#include <vector>

namespace rawstudio::professional {
enum Control {
    Whites, Blacks, Compression, ToneShadows, ToneDarks, ToneLights, ToneHighlights,
    Saturation, Vibrance, Mono, GradeBlend, GradeBalance, SkinProtection, HighlightProtection,
    Texture, Clarity, Dehaze, Vignette, Midpoint, Roundness, Feather, VignetteProtect,
    Grain, GrainSize, Roughness, GrainColor, GrainShadow, GrainMid, GrainLight, GrainSeed,
    SoftLight, Bloom, Halation, Fade, SoftFocus, Sharpen, Radius, Detail, SharpenMask, EdgeProtection,
    Denoise, NoiseDetail, NoiseContrast, ChromaNoise, ChromaDetail, ChromaSmooth,
    PointHue, PointWidth, PointSoft, PointSat, PointShift, PointLight, PointChroma, PointLuma, PointExclude, Count
};
constexpr int hsl_begin = Count, wheel_begin = Count + 24, mono_begin = Count + 36, curve_begin = Count + 44;
constexpr int packet_size = curve_begin + 5 * 256;
constexpr float pi = 3.14159265358979323846f;
inline float unit(float v) { return std::clamp(v, 0.f, 1.f); }
inline float mix(float a, float b, float t) { return a + (b - a) * t; }
inline float smooth(float a, float b, float x) {
    const float t = unit((x - a) / (b - a));
    return t * t * (3.f - 2.f * t);
}
inline float luminance(const Rgb& p) { return p[0] * .212639f + p[1] * .715169f + p[2] * .072192f; }
inline Rgb mix(const Rgb& a, const Rgb& b, float t) {
    return {mix(a[0], b[0], t), mix(a[1], b[1], t), mix(a[2], b[2], t)};
}
inline void set_luma(Rgb& p, float before, float after) {
    const float k = after / std::max(before, 1e-6f);
    for (auto& v : p) v = before > 1e-6f ? v * k : after;
}
inline Rgb gamut(Rgb p) {
    const float y = unit(luminance(p));
    const float lo = std::min({p[0],p[1],p[2]});
    const float hi = std::max({p[0],p[1],p[2]});
    float scale = 1.f;
    if (lo < 0.f) scale = std::min(scale, y / (y - lo));
    if (hi > 1.f) scale = std::min(scale, (1.f - y) / (hi - y));
    for (auto& v : p) v = unit(y + (v - y) * scale);
    return p;
}
inline Rgb to_lab(const Rgb& c) {
    const float l = std::cbrt(.41222147f*c[0] + .53633254f*c[1] + .05144599f*c[2]);
    const float m = std::cbrt(.21190350f*c[0] + .68069955f*c[1] + .10739696f*c[2]);
    const float s = std::cbrt(.08830246f*c[0] + .28171884f*c[1] + .62997870f*c[2]);
    return {.21045426f*l + .79361779f*m - .00407205f*s,
        1.97799850f*l - 2.42859221f*m + .45059371f*s,
        .02590404f*l + .78277177f*m - .80867577f*s};
}
inline Rgb from_lab(const Rgb& c) {
    const float L = c[0] + .39633778f*c[1] + .21580376f*c[2];
    const float M = c[0] - .10556135f*c[1] - .06385417f*c[2];
    const float S = c[0] - .08948418f*c[1] - 1.29148555f*c[2];
    const float l = L*L*L, m = M*M*M, s = S*S*S;
    return {4.07674166f*l - 3.30771159f*m + .23096993f*s,
        -1.26843800f*l + 2.60975740f*m - .34131940f*s,
        -.00419609f*l - .70341861f*m + 1.70761470f*s};
}
inline float hash(int x, int y, uint32_t seed) {
    uint32_t h = uint32_t(x) * 0x85ebca6bu ^ uint32_t(y) * 0x9e3779b9u ^ seed;
    h ^= h >> 16; h *= 0x7feb352du; h ^= h >> 15; h *= 0x846ca68bu; h ^= h >> 16;
    return (h >> 8) * (1.f / 16777216.f) - .5f;
}
inline float noise(float x, float y, uint32_t seed) {
    const int i = int(std::floor(x)), j = int(std::floor(y));
    const float a = smooth(0.f, 1.f, x - i), b = smooth(0.f, 1.f, y - j);
    return mix(mix(hash(i,j,seed), hash(i+1,j,seed), a),
        mix(hash(i,j+1,seed), hash(i+1,j+1,seed), a), b);
}

class Processor {
public:
    explicit Processor(const std::vector<float>& data) : data_(data) {
        if (data_.size() < packet_size) { data_.clear(); return; }
        enabled_ = data_.size()>=packet_size+8 && data_[packet_size]>=2.f && data_[packet_size+1]>0.f;
        color_ = val(Saturation) || val(Vibrance) || val(Mono) || val(PointSat) || val(PointShift) || val(PointLight);
        for (int i = hsl_begin; i < curve_begin; ++i) {
            if (i >= wheel_begin && i < mono_begin && (i - wheel_begin) % 3 == 0) continue;
            color_ |= data_[i] != 0.f;
        }
        for (int c=0; c<5; ++c)
            for (int i=0; i<256; ++i) changed_curve_[c] |= std::abs(data_[curve_begin+c*256+i]-i/255.f)>1e-6f;
        for(bool curve:changed_curve_) enabled_|=curve;
        tone_ = val(Whites) || val(Blacks) || val(Compression) || val(ToneShadows) || val(ToneDarks) ||
            val(ToneLights) || val(ToneHighlights) || changed_curve_[0] || changed_curve_[1] ||
            changed_curve_[2] || changed_curve_[3] || changed_curve_[4];
        enabled_ |= color_ || tone_ || val(Texture) || val(Clarity) || val(Dehaze) || val(Vignette) ||
            val(Grain) || val(SoftLight) || val(Bloom) || val(Halation) || val(Fade) || val(SoftFocus) ||
            val(Sharpen) || val(Denoise) || val(ChromaNoise);
    }
    bool active() const {
        if (data_.empty()) return false;
        return enabled_;
    }

    bool samples_neighbors() const {
        return active() && (val(Texture) || val(Clarity) || val(Dehaze) || val(SoftLight) || val(Bloom) ||
            val(Halation) || val(SoftFocus) || val(Sharpen) || val(Denoise) || val(ChromaNoise));
    }

    template<class Sample>
    Rgb apply(Rgb p, int x, int y, int w, int h, float u, float v, Sample sample) const {
        if (!active()) return p;
        const float luma = luminance(p);
        auto average = [&](float radius, float edge) {
            const float aspect = std::max(w,h) / 1400.f;
            const int r = std::max(1, int(std::round(radius * aspect)));
            Rgb sum = p;
            float total = 1.f;
            for (const auto& d : offsets_) {
                const Rgb q = sample(std::clamp(x + r*d[0], 0,w-1),std::clamp(y + r*d[1],0,h-1));
                const float delta = std::abs(luminance(q) - luma);
                const float wt = 1.f / (1.f + edge * delta * delta);
                for (int c=0; c<3; ++c) sum[c] += q[c] * wt;
                total += wt;
            }
            for (auto& c : sum) c /= total;
            return sum;
        };
        if (val(Denoise)) {
            const auto low = average(1.1f+2.f*(1.f-val(NoiseDetail)), 70.f+180.f*val(NoiseDetail));
            const float gain = val(Denoise) * (.4f+.6f*(1.f-smooth(.22f,.7f,luma))) *
                (1.f - val(NoiseContrast)*smooth(.012f,.12f,std::abs(luma-luminance(low))));
            set_luma(p, luma, mix(luma,luminance(low),gain));
        }
        if (val(ChromaNoise)) {
            const auto low = average(2.f + 6.f*val(ChromaSmooth), 35.f + 240.f*val(ChromaDetail));
            const float lp = luminance(p), lq = luminance(low);
            for (int c=0; c<3; ++c) p[c] += val(ChromaNoise)*.85f*((low[c]-lq)-(p[c]-lp));
        }
        if (val(Texture)) {
            const float small = luminance(average(1.1f, 230.f));
            const float medium = luminance(average(3.8f, 180.f));
            const float band = .55f*(luma-small) + .45f*(small-medium);
            set_luma(p,luminance(p),std::max(0.f,luminance(p)+val(Texture)*band*(1.f-smooth(.09f,.34f,std::abs(band)))));
        }
        if (val(Clarity)) {
            const float band = luma - luminance(average(10.f, 70.f));
            const float mid = 4.f * unit(luma) * (1.f-unit(luma));
            set_luma(p,luminance(p),std::max(0.f,luminance(p) + val(Clarity)*.85f*mid*band*(1.f-smooth(.12f,.4f,std::abs(band)))));
        }
        if (val(Sharpen)) {
            const float band = luma - luminance(average(.5f+4.f*val(Radius), 12.f+120.f*val(EdgeProtection)));
            const float wgt = smooth(.0005f+.024f*val(SharpenMask), .018f+.065f*val(SharpenMask), std::abs(band));
            const float gain = val(Sharpen)*(.5f+val(Detail))*wgt;
            set_luma(p,luminance(p),std::max(0.f,luminance(p)+std::clamp(gain*band,-.15f,.15f)));
        }
        if (val(Dehaze)) {
            const auto neighborhood = average(12.f, 12.f);
            const float dark = std::max(0.f,std::min({p[0],p[1],p[2],neighborhood[0],neighborhood[1],neighborhood[2]}));
            const float veil = val(Dehaze)*(.03f+.42f*dark)*(1.f-.6f*smooth(.65f,.98f,luma));
            for (auto& c : p) c = std::max(0.f,(c - veil*.82f) / (1.f-veil));
        }
        if (tone_) p = tone(p);
        if (color_) p = color(p);
        if (val(SoftFocus)) p = mix(p, average(4.f+12.f*val(SoftFocus), 2.f), val(SoftFocus)*.62f);
        if (val(SoftLight) || val(Bloom) || val(Halation)) {
            const auto low = average(16.f, 0.f);
            const float glow = smooth(.45f,.95f,luminance(low));
            for (int c=0;c<3;++c) {
                p[c] += val(SoftLight)*.28f*low[c]*(1.f-p[c]);
                p[c] += val(Bloom)*.23f*glow*low[c]*(1.f-p[c]);
                p[c] += val(Halation)*.23f*glow*(1.f-smooth(.65f,1.f,luma))*(c==0?1.f:c==1?.34f:.09f);
            }
        }
        if (val(Fade)) for (auto& c : p) c = mix(c, .09f+.83f*c, val(Fade));
        if (val(Vignette)) {
            const float dx = std::abs(2.f*u-1.f), dy = std::abs(2.f*v-1.f);
            const float shape = 2.f+1.5f*val(Roundness);
            const float d = std::pow(.5f*(std::pow(dx,shape)+std::pow(dy,shape)),1.f/shape);
            const float edge = smooth(val(Midpoint)*.85f, val(Midpoint)*.85f+val(Feather),d);
            const float protect = 1.f - val(VignetteProtect)*smooth(.4f,.95f,luminance(p));
            for (auto& c : p) c *= std::exp2(val(Vignette)*1.45f*edge*protect);
        }
        if (val(Grain)) {
            const uint32_t seed = uint32_t(val(GrainSeed));
            const float scale = 2300.f / (.7f + 5.f*val(GrainSize));
            const float l = unit(luminance(p));
            const float low = 1.f-smooth(.12f,.55f,l), high=smooth(.48f,.95f,l);
            const float gain = .28f*val(Grain)*(low*val(GrainShadow)+high*val(GrainLight)+(1.f-low-high)*val(GrainMid))*
                std::sqrt(std::max(.02f, l*(1.f-l)));
            const float shared = mix(noise(u*scale,v*scale,seed),noise(u*scale*1.9f,v*scale*1.9f,seed+7),val(Roughness));
            for (int c=0;c<3;++c) p[c] += gain*mix(shared,noise(u*scale,v*scale,seed+53u*(c+1)),val(GrainColor));
        }
        return cube(gamut(p));
    }
private:
    std::vector<float> data_;
    bool enabled_=false;
    bool color_{}, tone_{};
    std::array<bool,5> changed_curve_{};
    static constexpr int offsets_[4][2] = {{-1,0},{1,0},{0,-1},{0,1}};
    float val(Control c) const { return data_[c]; }
    float curve(int c, float v) const {
        if (!changed_curve_[c]) return v;
        const float t = unit(v)*255.f;
        const int k = std::min(254,int(t));
        const auto* table = data_.data()+curve_begin+c*256;
        return mix(table[k],table[k+1],t-k);
    }
    Rgb cube(Rgb p) const {
        if(data_.size() < packet_size+8) return p;
        const auto* h=data_.data()+packet_size;
        const int n=int(h[0]);
        if(n<2 || n>33 || data_.size()<packet_size+8+size_t(n)*n*n*3 || h[1]<=0.f) return p;
        int i[3]; float f[3];
        for(int c=0;c<3;++c){
            float span=h[5+c]-h[2+c];
            if(span<=0.f) return p;
            float x=unit((encode_srgb(p[c])-h[2+c])/span)*(n-1);
            i[c]=std::min(n-2,int(x)); f[c]=x-i[c];
        }
        Rgb q{};
        for(int z=0;z<2;++z) for(int y=0;y<2;++y) for(int x=0;x<2;++x){
            size_t start=8+3*(i[0]+x+n*(i[1]+y+n*(i[2]+z)));
            float w=(x?f[0]:1.f-f[0])*(y?f[1]:1.f-f[1])*(z?f[2]:1.f-f[2]);
            for(int c=0;c<3;++c) q[c]+=w*h[start+c];
        }
        for(int c=0;c<3;++c) q[c]=decode_srgb(unit(q[c]));
        return mix(p,q,unit(h[1]));
    }
    Rgb tone(Rgb p) const {
        const float y = unit(luminance(p));
        const float shadows = 1.f-smooth(.03f,.29f,y);
        const float darks = smooth(.05f,.2f,y)*(1.f-smooth(.27f,.53f,y));
        const float lights = smooth(.28f,.51f,y)*(1.f-smooth(.63f,.88f,y));
        const float highlights = smooth(.62f,.96f,y);
        const float radius = val(ToneShadows)*shadows + val(ToneDarks)*darks + val(ToneLights)*lights + val(ToneHighlights)*highlights;
        const float white = smooth(.55f,.98f,y);
        const float black = 1.f-smooth(.015f,.22f,y);
        float value = y + .24f*val(Whites)*white + .10f*val(Blacks)*black +
            .34f*radius*y*(1.f-y) + .58f*val(Compression)*(0.42f-y)*y*(1.f-y);
        value = curve(4,unit(value));
        set_luma(p,y,value);
        for(int c=0;c<3;++c) p[c] = curve(c+1,curve(0,p[c]));
        return p;
    }
    Rgb color(Rgb p) const {
        auto lab = to_lab(gamut(p));
        const float chroma = std::hypot(lab[1],lab[2]);
        float angle = std::atan2(lab[2],lab[1]);
        const float deg = (angle*180.f/pi) + (angle < 0.f ? 360.f : 0.f);
        const float skin = smooth(.018f,.11f,chroma)*(1.f-smooth(18.f,44.f,std::abs(deg-51.f)));
        constexpr float centers[] ={27.f,54.f,103.f,145.f,194.f,259.f,296.f,332.f};
        float sat = 0.f, light = 0.f, shift = 0.f, graymix = 0.f, total = 0.f;
        for (int i=0;i<8;++i) {
            const float d = std::abs(std::remainder(deg-centers[i],360.f));
            const float wt = 1.f-smooth(0.f,61.f,d);
            shift += wt*data_[hsl_begin+3*i];
            sat += wt*data_[hsl_begin+3*i+1];
            light += wt*data_[hsl_begin+3*i+2];
            graymix += wt*data_[mono_begin+i];
            total += wt;
        }
        const float hueWeight = smooth(.003f,.055f,chroma)/std::max(1.f,total);
        const float pointDist = std::abs(std::remainder(deg-val(PointHue),360.f))/180.f;
        const float pointMask = (1.f - smooth(val(PointWidth)*.65f,val(PointWidth)+val(PointSoft)*.35f,pointDist)) *
            (1.f-smooth(.08f,.42f,std::abs(chroma*3.f-val(PointChroma)))) *
            (1.f-smooth(.12f,.68f,std::abs(lab[0]-val(PointLuma))));
        const float point = (val(PointExclude) ? 1.f-pointMask : pointMask) * smooth(.006f,.08f,chroma);
        angle += .69f*(shift*hueWeight + val(PointShift)*point);
        const float c = std::max(0.f,chroma * (1.f+val(Saturation)+sat*hueWeight + val(PointSat)*point+
            val(Vibrance)*(1.f-smooth(.035f,.26f,chroma))*(1.f-.65f*skin)));
        lab[0] += (light*hueWeight+val(PointLight)*point)*.19f;
        lab[1] = c*std::cos(angle);
        lab[2] = c*std::sin(angle);
        const float pos = unit(lab[0] - .28f*val(GradeBalance));
        const float overlap = .12f+.55f*val(GradeBlend);
        float dark = 1.f-smooth(.37f-overlap*.5f,.37f+overlap*.5f,pos);
        float bright = smooth(.68f-overlap*.5f,.68f+overlap*.5f,pos);
        const float mid = 1.f - dark - bright;
        const float weights[] = {dark,mid,bright,1.f};
        for (int i=0;i<4;++i) {
            const float* wheel = data_.data()+wheel_begin+3*i;
            if (wheel[1]==0.f && wheel[2]==0.f) continue;
            const float protection = (1.f-val(SkinProtection)*skin)*(1.f-val(HighlightProtection)*smooth(.73f,.98f,lab[0]));
            const float a = wheel[0]*pi/180.f;
            const float gain = weights[i]*protection*.19f*wheel[1];
            lab[1] += std::cos(a)*gain;
            lab[2] += std::sin(a)*gain;
            lab[0] += weights[i]*protection*.22f*wheel[2];
        }
        if (val(Mono)) {
            lab[0] += .28f*graymix*hueWeight;
            lab[1] = lab[2] = 0.f;
        }
        lab[0] = unit(lab[0]);
        return gamut(from_lab(lab));
    }
};
} // namespace rawstudio::professional
