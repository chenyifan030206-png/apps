#include "engine.hpp"
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <cmath>

namespace qy {
namespace {
struct Map {
    void* base=nullptr;
    size_t length=0;
    explicit Map(const std::string& path,int w,int h) {
        check_size(w,h);
        length=size_t(w)*h*4;
        int fd=open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if(fd<0) throw std::runtime_error("无法读取解码缓存");
        struct stat st{};
        if(fstat(fd,&st) || st.st_size!=off_t(length)) {
            close(fd);
            throw std::runtime_error("解码缓存长度与图像尺寸不一致");
        }
        base=mmap(nullptr,length,PROT_READ,MAP_PRIVATE,fd,0);
        close(fd);
        if(base==MAP_FAILED) throw std::runtime_error("无法映射解码缓存");
    }
    ~Map(){munmap(base,length);}
    Map(const Map&)=delete;
};
template<typename Fn> void withSource(const Session& s,bool preview,ExportControl* progress,Fn fn) {
    if(s.type==1) { const RawFrame frame(s.source.c_str(),preview,progress); fn(frame); }
    else if(s.type==2) { const TiffFrame frame(s.source.c_str()); fn(frame); }
    else if(s.type==0 || s.type==3 || s.type==4) {
        const Map map(s.source,s.sourceWidth,s.sourceHeight);
        const BitmapFrame frame{static_cast<const uint8_t*>(map.base),s.sourceWidth,s.sourceHeight,
                                (s.type==3 || s.type==4),s.type==3};
        fn(frame);
    } else throw std::invalid_argument("不支持的图像类型");
}
template<class Image> void write(const Image& image,const std::string& out,int format,int quality,ExportControl& ctl) {
    ExportRowTimings timing;
    ctl.total=image.crop.h;
    ctl.phase=1;
    bool ok=false;
    if(format==2) ok=write_tiff(image,out.c_str(),-1,timing,2,&ctl);
    else {
        using File=std::unique_ptr<FILE,decltype(&fclose)>;
        File fp(std::fopen(out.c_str(),"wb"),fclose);
        if(!fp) throw std::runtime_error("无法写入临时文件");
        ok=format==0 ? write_jpeg(image,fp.get(),quality,timing,2,&ctl)
                     : write_png(image,fp.get(),timing,2,&ctl);
        ok=(std::fclose(fp.release())==0)&&ok;
    }
    if(ctl.cancelled) throw std::runtime_error("导出已取消");
    if(!ok) throw std::runtime_error("照片编码失败或空间不足");
}
}
Parameters parameters(const std::vector<float>& a,int space) {
    if(a.size()!=40 || space<0 || space>2) throw std::invalid_argument("编辑参数长度错误");
    for(float x:a) if(!std::isfinite(x) || x < -10000 || x > 10000) throw std::invalid_argument("无效调节值");
    auto read=[&](int i,float lo=-1.f,float hi=1.f){return std::clamp(a[i],lo,hi);};
    Parameters p{read(0,-5,5),read(1),read(2),read(3),read(4),read(5),0,{},space};
    namespace pro=rawstudio::professional;
    std::vector<float>& v=p.pro;
    v.resize(pro::packet_size+8,0.f);
    for(int c=0;c<5;c++) for(int i=0;i<256;i++) v[pro::curve_begin+256*c+i]=i/255.f;
    v[pro::Saturation]=read(6); v[pro::Vibrance]=read(7); v[pro::Mono]=read(8,0);
    v[pro::Whites]=read(9); v[pro::Blacks]=read(10); v[pro::Texture]=read(11);
    v[pro::Clarity]=read(12); v[pro::Dehaze]=read(13); v[pro::Vignette]=read(14);
    v[pro::Sharpen]=read(15,0); v[pro::Denoise]=read(16,0); v[pro::ChromaNoise]=read(17,0);
    v[pro::Grain]=read(18,0); v[pro::Fade]=read(19,0); v[pro::Bloom]=read(20,0);
    v[pro::Midpoint]=.45f; v[pro::Feather]=.6f; v[pro::VignetteProtect]=.25f;
    v[pro::Detail]=v[pro::EdgeProtection]=v[pro::NoiseDetail]=v[pro::NoiseContrast]=.5f;
    v[pro::ChromaDetail]=v[pro::ChromaSmooth]=.5f; v[pro::SharpenMask]=.3f; v[pro::Radius]=.33f;
    v[pro::GradeBlend]=.5f; v[pro::SkinProtection]=.35f; v[pro::HighlightProtection]=.4f;
    v[pro::GrainSeed]=173; v[pro::Roughness]=.5f; v[pro::GrainSize]=.25f;
    v[pro::GrainShadow]=.8f; v[pro::GrainMid]=.8f; v[pro::GrainLight]=.35f;
    v[pro::Compression]=read(33); v[pro::SoftLight]=read(34,0);
    v[pro::Halation]=read(35,0); v[pro::SoftFocus]=read(36,0);
    // Store normalised crop after rotation, just like Android V2.4 output_crop.
    const bool mask=read(28,-3,3)!=0;
    v.insert(v.end(),{read(21,-45,45),std::round(read(22,0,3)),read(23,0),0,0,0,1,1,
                       read(37),read(38),read(39),-1,mask?1.f:0.f});
    if(mask) {
        v.insert(v.end(),{1,0,1,0,read(28,-3,3)});
        v.resize(v.size()+13,0.f);
        v.insert(v.end(),{1,0,0,read(29,0),read(30,0),read(31,.03f),read(31,.03f),read(32,.02f),0});
    }
    if(!(a[24]>=0 && a[25]>=0 && a[26]<=1 && a[27]<=1 && a[24]<a[26] && a[25]<a[27]))
        throw std::invalid_argument("裁剪范围无效");
    v.insert(v.end(),{2,a[24],a[25],a[26],a[27]});
    return p;
}
Session::Session(std::string path,int mode,int width,int height):
    source(std::move(path)),type(mode),sourceWidth(width),sourceHeight(height) {
    withSource(*this,true,nullptr,[&](const auto& frame){
        const float step=std::max(1.f,std::max(frame.width,frame.height)/1400.f);
        proxy.width=std::max(1,int(std::lround(frame.width/step)));
        proxy.height=std::max(1,int(std::lround(frame.height/step)));
        proxy.scene_referred=frame.scene_referred;
        proxy.has_alpha=frame.has_alpha;
        proxy.data.resize(size_t(proxy.width)*proxy.height);
        double total=0; int count=0;
        for(int y=0;y<proxy.height;y++) for(int x=0;x<proxy.width;x++){
            int l=int(int64_t(x)*frame.width/proxy.width),r=int(int64_t(x+1)*frame.width/proxy.width);
            int t=int(int64_t(y)*frame.height/proxy.height),b=int(int64_t(y+1)*frame.height/proxy.height);
            Pixel px{{},0};
            for(int j=t;j<b;j++) for(int i=l;i<r;i++) {
                auto sample=frame.pixel(i,j); px.alpha+=sample.alpha;
                for(int k=0;k<3;k++) px.rgb[k]+=sample.rgb[k]*sample.alpha;
            }
            if(px.alpha>0) {
                for(float& c:px.rgb) c/=px.alpha;
                if(!(x%6 || y%6)) { total+=std::log(std::max(.01f,.2627f*px.rgb[0]+.678f*px.rgb[1]+.0593f*px.rgb[2])); count++; }
            }
            px.alpha/=float((r-l)*(b-t));
            proxy.data[size_t(y)*proxy.width+x]=px;
        }
        if(count) recommendedEv=std::clamp(float(std::log2(.18/std::exp(total/count))),-2.f,2.f);
    });
}
Display Session::render(const std::vector<float>& values) const {
    const OutputImage<Preview> out(proxy,parameters(values,0),true,false);
    Display result{out.crop.w,out.crop.h,{}};
    result.rgba.resize(size_t(result.width)*result.height*4);
    for(int y=0;y<result.height;y++) for(int x=0;x<result.width;x++) {
        const Pixel p=out.pixel(x,y);
        const Rgb rgb=preview_over_white(p.rgb,p.alpha);
        auto* px=result.rgba.data()+4*(size_t(y)*result.width+x);
        for(int c=0;c<3;c++) px[c]=uint8_t(std::lround(encode_srgb(rgb[c])*255.f));
        px[3]=255;
    }
    return result;
}
void Session::save(const std::string& output,const std::vector<float>& values,int format,
                   int quality,int space,ExportControl& ctl,const std::vector<uint8_t>& stamp) const {
    if(format<0 || format>2 || quality<1 || quality>100 || source==output || output.empty())
        throw std::invalid_argument("导出设置无效");
    const auto p=parameters(values,space);
    if(!stamp.empty() && stamp.size()!=768*96*4) throw std::invalid_argument("水印尺寸错误");
    // Only write a fresh, private staging file; the picker is called after success.
    int fd=open(output.c_str(),O_CREAT|O_EXCL|O_WRONLY,0600);
    if(fd<0) throw std::runtime_error("临时文件已存在或不可用");
    close(fd);
    try {
        if(ctl.cancelled) throw std::runtime_error("导出已取消");
        withSource(*this,false,&ctl,[&](const auto& frame) {
            const OutputImage image(frame,p,false,true);
            if(stamp.empty()) write(image,output,format,quality,ctl);
            else {
                const BitmapFrame mark{stamp.data(),768,96,true,false};
                const float w=std::min(.42f,.19f*image.crop.h*8.f/image.crop.w);
                const float h=w*image.crop.w/(8.f*image.crop.h);
                const WatermarkedImage marked(image,WatermarkInput{mark,{0,0,0,0,0,.98f-w,.98f-h,w,h}});
                write(marked,output,format,quality,ctl);
            }
        });
        if(ctl.cancelled) throw std::runtime_error("导出已取消");
        ctl.phase=2;
    } catch(...) { unlink(output.c_str());throw; }
}
}
