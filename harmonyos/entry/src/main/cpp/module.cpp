#include "engine.hpp"
#ifdef QY_HOST_NODE
#include <node_api.h>
#else
#include <napi/native_api.h>
#include <napi/native_node_api.h>
#endif
#include <array>
#include <unordered_map>
#include <mutex>
#include <utility>
namespace {
using namespace qy;
void check(napi_status status) { if(status!=napi_ok) throw std::runtime_error("原生参数或内存分配错误"); }
napi_value number(napi_env env,double x) { napi_value value;check(napi_create_double(env,x,&value));return value; }
int integer(napi_env env,napi_value value) {int32_t x;check(napi_get_value_int32(env,value,&x));return x;}
std::string string(napi_env e,napi_value v) {
    std::array<char,4096> buffer{};size_t n=0;
    check(napi_get_value_string_utf8(e,v,buffer.data(),buffer.size(),&n));
    if(!n || n>=buffer.size()-1 || strlen(buffer.data())!=n) throw std::runtime_error("文件路径无效");
    return std::string(buffer.data(),n);
}
template<class T> std::vector<T> buffer(napi_env e,napi_value v,size_t limit) {
    size_t bytes=0;void* p=nullptr;
    check(napi_get_arraybuffer_info(e,v,&p,&bytes));
    if(bytes==0) return {};
    if(!p || bytes!=limit*sizeof(T)) throw std::invalid_argument("缓冲区长度错误");
    std::vector<T> copy(limit); std::memcpy(copy.data(),p,bytes); return copy;
}
struct Slot {
    std::shared_ptr<Session> image;
    std::shared_ptr<ExportControl> writer;
};
std::mutex lock;
std::unordered_map<int,Slot> sessions;
int nextId=0;
enum class Kind { Open, Render, Save };
struct Task {
    Kind kind;
    int id=0,mode=0,width=0,height=0,quality=0,space=0;
    std::shared_ptr<Session> image;
    std::shared_ptr<ExportControl> writer;
    std::string path,error;
    std::vector<float> packet;
    std::vector<uint8_t> stamp;
    Display view;
    napi_deferred pending=nullptr;
    napi_async_work job=nullptr;
};
void execute(napi_env,void* data) {
    auto& t=*static_cast<Task*>(data);
    try {
        if(t.kind==Kind::Open) t.image=std::make_shared<Session>(t.path,t.mode,t.width,t.height);
        else if(t.kind==Kind::Render) t.view=t.image->render(t.packet);
        else t.image->save(t.path,t.packet,t.mode,t.quality,t.space,*t.writer,t.stamp);
    } catch(const std::exception& ex){ t.error=ex.what(); }
      catch(...){ t.error="图像处理异常"; }
}
void finishWriter(const Task& t){
    if(t.kind!=Kind::Save || !t.writer) return;
    std::lock_guard<std::mutex> guard(lock);
    auto it=sessions.find(t.id);
    if(it!=sessions.end() && it->second.writer==t.writer) it->second.writer.reset();
}
void complete(napi_env e,napi_status status,void* ptr) {
    std::unique_ptr<Task> t(static_cast<Task*>(ptr));
    finishWriter(*t);
    try {
        if(status!=napi_ok || !t->error.empty()) throw std::runtime_error(t->error.empty()?"任务已停止":t->error);
        napi_value result;
        check(napi_create_object(e,&result));
        auto set=[&](const char* k,napi_value v){check(napi_set_named_property(e,result,k,v));};
        if(t->kind==Kind::Open) {
            std::lock_guard<std::mutex> guard(lock);
            if(sessions.size()>=4) throw std::runtime_error("请先关闭其他照片");
            const int id=++nextId;
            set("id",number(e,id));set("ev",number(e,t->image->recommendedEv));
            set("width",number(e,t->image->proxy.width));set("height",number(e,t->image->proxy.height));
            sessions.emplace(id,Slot{t->image,nullptr});
        } else if(t->kind==Kind::Render) {
            napi_value bytes;void* p=nullptr;
            check(napi_create_arraybuffer(e,t->view.rgba.size(),&p,&bytes));
            if(!p) throw std::bad_alloc();
            std::memcpy(p,t->view.rgba.data(),t->view.rgba.size());
            set("rgba",bytes);set("width",number(e,t->view.width));set("height",number(e,t->view.height));
        } else check(napi_get_undefined(e,&result));
        check(napi_resolve_deferred(e,t->pending,result));
    } catch(const std::exception& ex) {
        napi_value message=nullptr,error=nullptr;
        napi_create_string_utf8(e,ex.what(),NAPI_AUTO_LENGTH,&message);
        napi_create_error(e,nullptr,message,&error);napi_reject_deferred(e,t->pending,error);
    }
    napi_delete_async_work(e,t->job);
}
template<Kind K> napi_value start(napi_env e,napi_callback_info info) {
    std::unique_ptr<Task> t;
    try {
        t=std::make_unique<Task>(); t->kind=K;
        size_t count=7; napi_value a[7]{};
        check(napi_get_cb_info(e,info,&count,a,nullptr,nullptr));
        if(count!=(K==Kind::Open?4:K==Kind::Render?2:7)) throw std::invalid_argument("参数个数错误");
        if constexpr(K==Kind::Open) {
            t->path=string(e,a[0]);t->mode=integer(e,a[1]);t->width=integer(e,a[2]);t->height=integer(e,a[3]);
        } else {
            t->id=integer(e,a[0]);t->packet=buffer<float>(e,a[1],40);
            if constexpr(K==Kind::Save) {
                t->path=string(e,a[2]);t->mode=integer(e,a[3]);t->quality=integer(e,a[4]);
                t->space=integer(e,a[5]);t->stamp=buffer<uint8_t>(e,a[6],768*96*4);
            }
            std::lock_guard<std::mutex> guard(lock);
            auto it=sessions.find(t->id);
            if(it==sessions.end()) throw std::runtime_error("照片已关闭");
            t->image=it->second.image;
            if constexpr(K==Kind::Save) {
                if(it->second.writer) throw std::runtime_error("已有导出任务");
                t->writer=it->second.writer=std::make_shared<ExportControl>();
            }
        }
        napi_value promise,label;check(napi_create_promise(e,&t->pending,&promise));
        check(napi_create_string_utf8(e,"QingyingImage",NAPI_AUTO_LENGTH,&label));
        check(napi_create_async_work(e,nullptr,label,execute,complete,t.get(),&t->job));
        check(napi_queue_async_work(e,t->job)); t.release();return promise;
    }catch(const std::exception& ex) {
        if(t) {finishWriter(*t);if(t->job)napi_delete_async_work(e,t->job);}
        napi_throw_error(e,nullptr,ex.what());return nullptr;
    }
}
template<int Command> napi_value control(napi_env env,napi_callback_info info) {
    try{
        napi_value arg;size_t count=1;
        check(napi_get_cb_info(env,info,&count,&arg,nullptr,nullptr));
        if(count!=1) throw std::invalid_argument("缺少照片编号");
        const auto id=integer(env,arg);double value=-1;
        std::lock_guard<std::mutex> guard(lock);auto it=sessions.find(id);
        if(it!=sessions.end()) {
            auto ctl=it->second.writer;
            if(ctl) {
                if(Command!=0) ctl->cancelled=true;
                int n=ctl->total.load(); value=n>0 ? double(ctl->completed.load())/n:0;
            }
            if(Command==2) sessions.erase(it);
        }
        return number(env,value);
    } catch(const std::exception& ex){napi_throw_error(env,nullptr,ex.what());return nullptr;}
}
napi_value init(napi_env env,napi_value exports) {
    const napi_property_descriptor descriptors[]={
        {"open",nullptr,start<Kind::Open>,nullptr,nullptr,nullptr,napi_default,nullptr},
        {"render",nullptr,start<Kind::Render>,nullptr,nullptr,nullptr,napi_default,nullptr},
        {"save",nullptr,start<Kind::Save>,nullptr,nullptr,nullptr,napi_default,nullptr},
        {"progress",nullptr,control<0>,nullptr,nullptr,nullptr,napi_default,nullptr},
        {"cancel",nullptr,control<1>,nullptr,nullptr,nullptr,napi_default,nullptr},
        {"close",nullptr,control<2>,nullptr,nullptr,nullptr,napi_default,nullptr}};
    if(napi_define_properties(env,exports,6,descriptors)!=napi_ok) return nullptr;
    return exports;
}
}
#ifdef QY_HOST_NODE
NAPI_MODULE(qingying,init)
#else
static napi_module qingyingModule={1,0,nullptr,init,"qingying",nullptr,{0}};
extern "C" __attribute__((constructor)) void RegisterQingying() { napi_module_register(&qingyingModule); }
#endif
