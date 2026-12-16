#pragma once
#include <sherpa-onnx/c-api/c-api.h>
#include <stdexcept>
#include <vector>
#include <fstream>
#include <algorithm>
#include <cmath>
namespace tx {
struct Resampler {
 const SherpaOnnxLinearResampler* state;
 explicit Resampler(int hz):state(SherpaOnnxCreateLinearResampler(hz,16000,.47f*std::min(hz,16000),6)){
   if(!state)throw std::runtime_error("resampler init");
 }
 ~Resampler(){SherpaOnnxDestroyLinearResampler(state);}
 Resampler(const Resampler&)=delete;
};
inline void resample(const std::string& src,const std::string& dst,int hz,int ch){
 using namespace std;
 if((ch!=1&&ch!=2)||hz<8000||hz>192000)throw runtime_error("format");
 ifstream in(src,ios::binary|ios::ate);long bytes=in.tellg();
 if(!in||bytes<=0||bytes%(ch*2)||bytes>long(hz)*ch*7202)throw runtime_error("PCM length");
 in.seekg(0);ofstream out(dst,ios::binary);
 Resampler left(hz),right(hz);
 vector<int16_t> buf(8192*ch);
 vector<float> mono(8192);
 while(bytes>0){
    int n=min<long>(8192,bytes/(2*ch));bytes-=n*ch*2;
    if(!in.read((char*)buf.data(),n*ch*2))throw runtime_error("PCM read");
    vector<int16_t> mix;
    for(int c=0;c<ch;c++){
      for(int i=0;i<n;i++)mono[i]=buf[i*ch+c]/32768.f;
      auto r=SherpaOnnxLinearResamplerResample(c?right.state:left.state,mono.data(),n,bytes==0);
      if(!r)throw runtime_error("resampling failed");
      if(c==0)mix.resize(r->n*ch);
      if(int(mix.size())!=r->n*ch){SherpaOnnxLinearResamplerResampleFree(r);throw runtime_error("channel mismatch");}
      for(int i=0;i<r->n;i++)mix[i*ch+c]=int16_t(clamp(lround(r->samples[i]*32768),-32768L,32767L));
      SherpaOnnxLinearResamplerResampleFree(r);
    }
    if(!out.write((char*)mix.data(),mix.size()*2))throw runtime_error("PCM write");
 }
 out.close();if(!out)throw runtime_error("PCM close");
}
}
