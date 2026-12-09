#pragma once
#include "professional.hpp"

namespace rawstudio::local_edits {
using professional::mix;
using professional::smooth;
using professional::unit;
constexpr int controls = 14;

struct Shape {
    int type, operation;
    float a, b, c, d, feather;
    std::vector<std::array<float, 2>> points;
    static constexpr int grid_edge=96;
    std::vector<float> grid;

    float weight(float x, float y, const Rgb& rgb, float expansion) const {
        const float f = std::max(.001f, unit(feather));
        if (type == 0) {
            const float dx = (x-a)/std::max(.005f,c+expansion);
            const float dy = (y-b)/std::max(.005f,d+expansion);
            return 1.f - smooth(1.f-f,1.f,std::hypot(dx,dy));
        }
        if (type == 1) {
            const float length = std::max(.005f,std::hypot(c-a,d-b));
            return 1.f - smooth(-f*.1f,length+f*.1f,((x-a)*(c-a)+(y-b)*(d-b))/length-expansion);
        }
        if (type == 2) {
            const float l = encode_srgb(professional::luminance(rgb));
            return smooth(a-f*.2f-expansion,a+ .001f-expansion,l) *
                   (1.f-smooth(b+expansion,b+f*.2f+expansion,l));
        }
        if (type == 3) {
            const auto lab = professional::to_lab(professional::gamut(rgb));
            const float chroma = std::hypot(lab[1],lab[2]);
            const float angle = std::atan2(lab[2],lab[1])*57.29578f;
            const float distance = std::abs(std::remainder(angle-a*360.f,360.f));
            const float radius = std::max(1.f,(b+expansion)*180.f);
            return smooth(.003f,.045f,chroma)*(1.f-smooth(radius*(1.f-f),radius,distance));
        }
        if(type==8 && !grid.empty()) {
            const float u=std::clamp(x*grid_edge-.5f,0.f,float(grid_edge-1));
            const float v=std::clamp(y*grid_edge-.5f,0.f,float(grid_edge-1));
            const int l=int(u), t=int(v), r=std::min(l+1,grid_edge-1), b=std::min(t+1,grid_edge-1);
            const float a=mix(grid[t*grid_edge+l],grid[t*grid_edge+r],u-l);
            const float z=mix(grid[b*grid_edge+l],grid[b*grid_edge+r],u-l);
            const float confidence=mix(a,z,v-t)+expansion;
            return smooth(.52f-f*.41f,.53f+f*.41f,confidence);
        }
        if (type == 4 || type == 5) {
            if (points.empty()) return 0.f;
            const bool polygon = type == 5 && points.size() >= 3;
            const float edge = std::max(.002f, a+expansion);
            float nearest = polygon ? 2.f : edge;
            bool inside = false;
            auto last = polygon ? points.back() : points.front();
            for (const auto& p : points) {
                const float dx=p[0]-last[0], dy=p[1]-last[1];
                if (polygon && ((last[1]>y)!=(p[1]>y)) && x<last[0]+dx*(y-last[1])/dy) inside=!inside;
                if (polygon || (x>=std::min(p[0],last[0])-edge && x<=std::max(p[0],last[0])+edge &&
                                y>=std::min(p[1],last[1])-edge && y<=std::max(p[1],last[1])+edge)) {
                    const float t=unit(((x-last[0])*dx+(y-last[1])*dy)/std::max(1.e-10f,dx*dx+dy*dy));
                    nearest=std::min(nearest,std::hypot(x-last[0]-dx*t,y-last[1]-dy*t));
                }
                last=p;
            }
            if (polygon) return smooth(-f*.09f,f*.09f,(inside?nearest:-nearest)+expansion);
            return 1.f-smooth(edge*(1.f-f),edge,nearest);
        }
        return 0.f;
    }
};

struct Layer {
    bool visible, inverted;
    float opacity, expansion;
    std::array<float, controls> values;
    std::vector<Shape> shapes;

    float weight(float x,float y,const Rgb& rgb) const {
        float w=0.f;
        for (const auto& shape:shapes) {
            const float s=shape.weight(x,y,rgb,expansion);
            if(shape.operation==0) w=std::max(w,s);
            else if(shape.operation==1) w*=1.f-s;
            else w*=s;
        }
        return (inverted?1.f-w:w)*opacity;
    }
};

class Edits {
public:
    explicit Edits(const std::vector<float>& packet) {
        if (packet.size()<professional::packet_size+8) return;
        const float dimension=packet[professional::packet_size];
        if (!(dimension>=0.f && dimension<=33.f)) return;
        const auto n=static_cast<size_t>(dimension);
        size_t idx=professional::packet_size+8+n*n*n*3;
        if (idx+13>packet.size()) return;
        auto next=[&] { return packet[idx++]; };
        for (auto& v:g) v=next();
        const float selection=next(), count=next();
        if (!(selection>=-1 && selection<24 && count>=0 && count<=24)) return;
        overlay=int(selection);
        for (int i=0; i<int(count) && idx+19<=packet.size(); ++i) {
            Layer layer{};
            layer.visible=next()>.5f; layer.inverted=next()>.5f;
            layer.opacity=unit(next()); layer.expansion=next();
            for(auto& val:layer.values) val=next();
            const float shapes=next();
            if (!(shapes>=0 && shapes<=24)) return;
            for(int j=0;j<int(shapes);++j) {
                if(idx+8>packet.size()) return;
                const float kind=next(), operation=next();
                if (!(kind>=0 && kind<=8 && operation>=0 && operation<=2)) return;
                Shape s{int(kind),int(operation),next(),next(),next(),next(),next(),{},{}};
                const float points=next();
                if (!(points>=0 && points<=160) || idx+2*size_t(points)>packet.size()) return;
                for (int p=0;p<int(points);++p) s.points.push_back({next(),next()});
                if(s.type==8) {
                    const size_t count=Shape::grid_edge*Shape::grid_edge;
                    if(idx+count>packet.size()) return;
                    s.grid.assign(packet.begin()+idx,packet.begin()+idx+count);
                    idx+=count;
                }
                layer.shapes.push_back(std::move(s));
            }
            layers.push_back(std::move(layer));
        }
        if (idx + 5 == packet.size() && packet[idx] == 2.f) {
            const auto* rc = packet.data() + idx + 1;
            if (rc[0] >= 0.f && rc[0] < rc[2] && rc[2] <= 1.f &&
                rc[1] >= 0.f && rc[1] < rc[3] && rc[3] <= 1.f)
                output_crop = {rc[0], rc[1], rc[2], rc[3]};
        }
    }

    std::array<float,11> g{0.f,0.f,0.f,0.f,0.f,0.f,1.f,1.f,0.f,0.f,0.f};
    int overlay=-1;
    std::array<float,4> output_crop{0.f,0.f,1.f,1.f};
    bool has_layers() const { return !layers.empty(); }
    bool samples_neighbors() const {
        return std::any_of(layers.begin(), layers.end(), [](const Layer& layer) {
            return layer.visible && (layer.values[7] || layer.values[8] || layer.values[10] ||
                layer.values[11] || layer.values[12] ||
                std::any_of(layer.shapes.begin(), layer.shapes.end(), [](const Shape& shape) {
                    return (shape.type == 6 || shape.type == 7) && !shape.points.empty();
                }));
        });
    }
    int turns() const { return int(g[1])&3; }
    bool transform() const { return g[0]!=0.f || turns() || g[2] || g[3] || g[8] || g[9] || g[10]; }

    struct SourceTransform {
        int turns;
        bool flip_x, flip_y;
        float width, height, output_width, output_height;
        float cosine, sine, scale, perspective_x, perspective_y, distortion;

        std::array<float,2> at(float u, float v) const {
            const float xx = u - .5f, yy = v - .5f;
            const float radial = 1.f + distortion * (xx * xx + yy * yy) * 1.6f;
            const float plane = std::max(.4f, 1.f + perspective_x * xx * .6f + perspective_y * yy * .6f);
            const float z = scale * plane;
            const float x = (cosine * xx * output_width + sine * yy * output_height) * radial / z;
            const float y = (-sine * xx * output_width + cosine * yy * output_height) * radial / z;
            const float rx = turns == 1 ? y : turns == 2 ? -x : turns == 3 ? -y : x;
            const float ry = turns == 1 ? -x : turns == 2 ? -y : turns == 3 ? x : y;
            return {width * .5f + (flip_x ? -rx : rx) - .5f, height * .5f + (flip_y ? -ry : ry) - .5f};
        }
    };

    SourceTransform prepare_source(float w, float h) const {
        const int t = turns();
        const float ow = t % 2 ? h : w, oh = t % 2 ? w : h;
        const float angle = g[0] * .01745329252f, ca = std::cos(angle), sa = std::sin(angle);
        const float zoom = 1.f + std::abs(g[8]) * .38f + std::abs(g[9]) * .38f + std::max(0.f, g[10]) * .45f;
        const float scale = std::max(std::abs(ca) + std::abs(sa) * oh / ow,
                                     std::abs(ca) + std::abs(sa) * ow / oh) * zoom;
        return {t, g[2] > .5f, g[3] > .5f, w, h, ow, oh, ca, sa, scale, g[8], g[9], g[10]};
    }

    float overlay_coverage(int x, int y, int w, int h, const Rgb& original) const {
        if (overlay < 0 || size_t(overlay) >= layers.size()) return 0.f;
        return layers[overlay].weight((x+.5f)/w, (y+.5f)/h, original);
    }

    template<class Sample>
    Rgb adjust(Rgb result,const Rgb& original,int x,int y,int w,int h,const Sample& sample) const {
        const float u=(x+.5f)/w,v=(y+.5f)/h;
        for(size_t index=0;index<layers.size();++index) {
            const auto& layer=layers[index];
            if(!layer.visible) continue;
            for(const auto& shape:layer.shapes) {
                if(shape.type<6 || shape.type>7 || shape.points.empty()) continue;
                const float radius=std::max(.003f,shape.points.front()[0]);
                const float distance=std::hypot(u-shape.a,v-shape.b);
                if(distance>=radius) continue;
                const float weight=(1.f-smooth(radius*(1.f-unit(shape.feather)),radius,distance))*layer.opacity;
                const int sx=std::clamp(int(x+(shape.c-shape.a)*w),0,w-1);
                const int sy=std::clamp(int(y+(shape.d-shape.b)*h),0,h-1);
                auto color=sample(sx,sy);
                if (shape.type==7) {
                    const int offset=std::max(1,int(radius*w*.85f));
                    const auto src=sample(std::clamp(sx+offset,0,w-1),sy);
                    const auto dst=sample(std::clamp(x+offset,0,w-1),y);
                    for(int c=0;c<3;++c) color[c]+=.65f*(dst[c]-src[c]);
                }
                for (int c=0;c<3;++c) result[c]=mix(result[c],color[c],weight);
            }
            const float weight=layer.weight(u,v,original);
            if(weight<=0.f) continue;
            if(std::none_of(layer.values.begin(),layer.values.end(),[](float f){return f!=0.f;})) continue;
            auto p=result;
            const auto& a=layer.values;
            const float l=professional::luminance(p);
            const float level=l*std::exp2(a[0]) + a[1]*(l-.18f)*.35f +
                a[2]*smooth(.33f,.9f,l)*.22f + a[3]*(1.f-smooth(.02f,.45f,l))*.12f;
            professional::set_luma(p,l,std::max(0.f,level));
            p[0]*=std::exp2(a[4]*.45f+a[5]*.16f);
            p[1]*=std::exp2(-a[5]*.24f);
            p[2]*=std::exp2(-a[4]*.48f+a[5]*.16f);
            const float y0=professional::luminance(p);
            for(float& c:p) c=y0+(c-y0)*(1.f+a[6]);
            if(a[7] || a[8] || a[10] || a[11] || a[12]) {
                const auto around=[&](int step, float tolerance) {
                    Rgb avg=original;
                    float sum=1.f;
                    const std::array<std::array<int,2>,4> offsets={{{-step,0},{step,0},{0,-step},{0,step}}};
                    const float target=professional::luminance(original);
                    for (const auto& d:offsets) {
                        const auto q=sample(std::clamp(x+d[0],0,w-1),std::clamp(y+d[1],0,h-1));
                        const float k=std::max(0.f,1.f-std::abs(professional::luminance(q)-target)/tolerance);
                        for(int c=0;c<3;++c) avg[c]+=q[c]*k;
                        sum+=k;
                    }
                    for(float& c:avg) c/=sum;
                    return avg;
                };
                const int scale=std::max(1,int(std::min(w,h)/1400.f+.5f));
                const auto fine=around(scale,.17f), medium=around(scale*3,.24f), coarse=around(scale*9,.30f);
                for(int c=0;c<3;++c) p[c]+=a[7]*(fine[c]-medium[c])+a[8]*(original[c]-coarse[c])*.55f+
                    a[10]*(original[c]-fine[c])*.85f+a[11]*(fine[c]-original[c])*.68f+a[12]*(medium[c]-original[c])*.65f;
            }
            const float dark=std::min({p[0],p[1],p[2]});
            for(float& c:p) c=(c-a[9]*std::max(0.f,dark)*.5f)*(1.f+.11f*a[9]);
            if (a[13]) {
                auto lab=professional::to_lab(professional::gamut(p));
                const float theta=a[13]*.55f, q=lab[1];
                lab[1]=q*std::cos(theta)-lab[2]*std::sin(theta);
                lab[2]=q*std::sin(theta)+lab[2]*std::cos(theta);
                p=professional::from_lab(lab);
            }
            p=professional::gamut(p);
            for(int c=0;c<3;++c) result[c]=mix(result[c],p[c],weight);
        }
        return result;
    }
private:
    std::vector<Layer> layers;
};
}
