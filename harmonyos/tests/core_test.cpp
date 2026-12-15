#include "engine.hpp"
#include <iostream>
#include <fstream>
#include <filesystem>
#include <limits>
using namespace qy;
static void require(bool x,const char* msg){if(!x) throw std::runtime_error(msg);}
template<class Fn> static void rejects(Fn fn){try{fn();}catch(const std::exception&){return;}throw std::runtime_error("expected rejection");}
int main(int argc,char**argv) {
    if(argc<2) return 2;
    std::string dir=argv[1];
    std::filesystem::create_directories(dir);
    auto file=dir+"/sample.rgba";
    {std::ofstream fp(file,std::ios::binary);for(int y=0;y<80;y++)for(int x=0;x<100;x++){
        unsigned char p[4]={static_cast<unsigned char>(2*x),static_cast<unsigned char>(y*3),55,255};
        fp.write(reinterpret_cast<char*>(p),4);
    }}
    Session s(file,0,100,80);
    std::vector<float> a(40,0); a[26]=a[27]=1;
    auto clean=s.render(a);require(clean.width==100&&clean.height==80,"dimensions");
    require(clean.rgba[4*50]==100,"neutral red roundtrip");
    a[0]=1; auto brighter=s.render(a); require(brighter.rgba[200]>clean.rgba[200],"EV");
    a[0]=0; a[22]=1; a[24]=a[25]=.25f; a[26]=a[27]=.75f;
    auto cropped=s.render(a);require(cropped.width==40 && cropped.height==50,"rotation and crop");
    a[28]=1; a[29]=a[30]=.5f; a[31]=.2f; a[32]=.4f;
    require(s.render(a).rgba!=cropped.rgba,"radial mask");
    a[15]=.2f; a[9]=.12f; a[11]=.15f;
    for(int i=0;i<3;i++){
        ExportControl ctl;
        auto out=dir+"/sample"+std::to_string(i);
        s.save(out,a,i,95,i,ctl);
        require(ctl.phase==2 && ctl.completed==50,"export progress");
        require(std::filesystem::file_size(out)>128,"export data");
        rejects([&]{ s.save(out,a,i,95,i,ctl); });
        if(i==2){Session t(out,2,0,0);require(t.proxy.width==40&&t.proxy.height==50,"TIFF readback");}
    }
    ExportControl cancelled;cancelled.cancelled=true;
    rejects([&]{s.save(dir+"/cancelled",a,0,95,0,cancelled);});
    require(!std::filesystem::exists(dir+"/cancelled"),"cancelled file");
    rejects([&]{s.save(file,a,1,95,0,cancelled);});
    rejects([&]{s.render({});});
    a[0]=std::numeric_limits<float>::quiet_NaN();rejects([&]{s.render(a);});a[0]=0;
    rejects([&]{Session bad(file,0,100,79);});
    rejects([&]{Session untrusted(file,1,0,0);});
    std::cout<<"Synthetic preview, crop, mask, encoder, cancellation, validation OK\n";
    for(int i=2;i<argc;i++){
        std::string input=argv[i];
        Session raw(input,1,0,0);
        std::vector<float> zero(40,0); zero[26]=zero[27]=1;
        auto view=raw.render(zero);
        require(view.width<=1400 && view.height<=1400,"RAW view cap");
        ExportControl c;auto out=dir+"/raw"+std::to_string(i)+".jpg";
        raw.save(out,zero,0,95,0,c);
        std::cout<<"RAW "<<i<<" preview "<<view.width<<"x"<<view.height<<", export rows "<<c.completed.load()<<", JPEG size "<<std::filesystem::file_size(out)<<"\n";
    }
}
