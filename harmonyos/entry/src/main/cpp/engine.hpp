#pragma once
#include "raw_frame.hpp"
#include <memory>
#include <string>
#include <vector>
namespace qy {
using namespace rawstudio;
struct Preview {
    int width{}, height{};
    bool scene_referred=false, has_alpha=false;
    std::vector<Pixel> data;
    Pixel pixel(int x,int y) const { return data[size_t(y)*width+x]; }
};
struct Display {
    int width{}, height{};
    std::vector<uint8_t> rgba;
};
struct Session {
    const std::string source;
    const int type, sourceWidth, sourceHeight;
    Preview proxy;
    float recommendedEv=0;
    explicit Session(std::string path,int mode,int width,int height);
    Display render(const std::vector<float>& values) const;
    void save(const std::string& output,const std::vector<float>& values,int format,
              int quality,int space,ExportControl& control,const std::vector<uint8_t>& stamp={}) const;
};
Parameters parameters(const std::vector<float>& values,int space);
}
