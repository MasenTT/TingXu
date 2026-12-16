#pragma once
#include "core.hpp"
#include <sherpa-onnx/c-api/c-api.h>
#include <numeric>
namespace tx {
// Match per-window diarization clusters using a representative speech sample.
// Only in RAM, scoped to the current file. Never persist a voiceprint.
struct Identity {
 const SherpaOnnxSpeakerEmbeddingExtractor *ex=nullptr;
 vector<vector<float>> refs;
 ~Identity(){if(ex)SherpaOnnxDestroySpeakerEmbeddingExtractor(ex);}
 vector<float> embed(const vector<float>&x,Span v){
   if(!ex||v.b-v.a<420)return {};
   HANDLE(s,SherpaOnnxSpeakerEmbeddingExtractorCreateStream(ex),SherpaOnnxDestroyOnlineStream);
   if(!s)return {};
   SherpaOnnxOnlineStreamAcceptWaveform(s.get(),rate,x.data()+v.a*16,16*min(4200,v.b-v.a));
   SherpaOnnxOnlineStreamInputFinished(s.get());
   if(!SherpaOnnxSpeakerEmbeddingExtractorIsReady(ex,s.get()))return {};
   HANDLE(p,SherpaOnnxSpeakerEmbeddingExtractorComputeEmbedding(ex,s.get()),SherpaOnnxSpeakerEmbeddingExtractorDestroyEmbedding);
   if(!p)return {};
   vector<float> z(p.get(),p.get()+SherpaOnnxSpeakerEmbeddingExtractorDim(ex));
   float norm=sqrt(inner_product(z.begin(),z.end(),z.begin(),0.0));
   if(!(norm>0))return {};
   for(auto&f:z)f/=norm;
   return z;
 }
 void apply(const string&root,const vector<float>&x,vector<Span>&v,int people,bool multi){
   if(v.empty())return;
   if(multi&&!ex){
     string path=root+"embedding.onnx";SherpaOnnxSpeakerEmbeddingExtractorConfig cfg{};
     cfg.model=path.c_str();cfg.num_threads=2;cfg.provider="cpu";
     ex=SherpaOnnxCreateSpeakerEmbeddingExtractor(&cfg);
   }
   vector<int> order; map<int,Span> best;
   for(auto t:v){if(!best.count(t.s))order.push_back(t.s);auto &b=best[t.s];if(t.b-t.a>b.b-b.a)b=t;}
   map<int,int> local;set<int> used;
   for(int label:order){
     auto vec=embed(x,best[label]);float maxSim=-2;int id=-1;
     for(int i=0;i<(int)refs.size();i++)if(!used.count(i)&&!vec.empty()&&refs[i].size()==vec.size()){
       float sim=inner_product(vec.begin(),vec.end(),refs[i].begin(),0.f);
       if(sim>maxSim){maxSim=sim;id=i;}
     }
     int cap=people>0?people:26;
     if((id<0||maxSim<.42f)&&(int)refs.size()<cap){id=refs.size();refs.push_back(vec);}
     else if(maxSim<.24f)id=-1;
     used.insert(id);local[label]=id;
   }
   for(auto&t:v)t.s=local[t.s];
 }
};
}
