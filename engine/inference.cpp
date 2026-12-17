#include "core.hpp"
#include <mutex>
#include <chrono>
#include "call_quality.hpp"
#include <sherpa-onnx/c-api/c-api.h>
namespace tx {
#define HANDLE(name,create,destroy) unique_ptr<remove_pointer_t<decltype(create)>,decltype(&destroy)> name((create),destroy)
namespace {
using Recognizer=const SherpaOnnxOfflineRecognizer*;
using Clock=std::chrono::steady_clock;
struct ModelSlot {
 mutex guard;
 Recognizer idle=nullptr;
 string model;
 Clock::time_point stamp{};
 Recognizer take(const string& requested) {
   Recognizer old=nullptr;bool matches=false;
   {
     lock_guard<mutex> lock(guard);
     swap(old,idle);
     matches=requested==model && Clock::now()-stamp<std::chrono::seconds(9);
   }
   if(matches)return old;
   if(old)SherpaOnnxDestroyOfflineRecognizer(old);
   return nullptr;
 }
 void store(Recognizer item,const string& path){
   {
     lock_guard<mutex> lock(guard);
     model=path;stamp=Clock::now();
     swap(item,idle);
   }
   if(item)SherpaOnnxDestroyOfflineRecognizer(item);
 }
};
ModelSlot cached;
}
void releaseIdleAsr(){cached.store(nullptr,"");}
struct Engine {
 bool reused=false;
 const SherpaOnnxOfflineRecognizer *asr=nullptr;
 const SherpaOnnxVoiceActivityDetector *vad=nullptr;
 const SherpaOnnxOfflineSpeakerDiarization *diar=nullptr;
 string root;
 explicit Engine(string path):root(path+"/"){
  string model=root+"asr.onnx", tokens=root+"tokens.txt",silero=root+"vad.onnx";
  for(auto &f:{model,tokens,silero})if(!ifstream(f))throw runtime_error("缺少模型文件");
  SherpaOnnxOfflineRecognizerConfig c{};
  c.feat_config.sample_rate=rate;c.feat_config.feature_dim=80;
  if(ifstream(root+"paraformer.flag"))c.model_config.paraformer.model=model.c_str();
  else c.model_config.sense_voice={model.c_str(),"zh",1};
  c.model_config.tokens=tokens.c_str(); c.model_config.num_threads=3;
  c.model_config.provider="cpu";c.decoding_method="greedy_search";
#ifdef __ANDROID__
  asr=cached.take(root);
  reused=asr!=nullptr;
#endif
  if(!asr)asr=SherpaOnnxCreateOfflineRecognizer(&c);
  if(!asr)throw runtime_error("语音模型加载失败");
  SherpaOnnxVadModelConfig v{};
  v.sample_rate=rate;v.num_threads=1;v.provider="cpu";
  v.silero_vad.model=silero.c_str();v.silero_vad.threshold=.34f;v.silero_vad.min_silence_duration=.32f;
  v.silero_vad.min_speech_duration=.12f;v.silero_vad.window_size=512;v.silero_vad.max_speech_duration=18.f;
  vad=SherpaOnnxCreateVoiceActivityDetector(&v,40);
  if(!vad){SherpaOnnxDestroyOfflineRecognizer(asr);throw runtime_error("人声检测初始化失败");}
 }
 ~Engine(){if(diar)SherpaOnnxDestroyOfflineSpeakerDiarization(diar);
  if(vad)SherpaOnnxDestroyVoiceActivityDetector(vad);if(asr)SherpaOnnxDestroyOfflineRecognizer(asr);}
 Engine(const Engine&)=delete;
 vector<Span> speech(const vector<float>& pcm) {
  SherpaOnnxVoiceActivityDetectorReset(vad);vector<Span> speech;
  auto pull=[&]{
    while(!SherpaOnnxVoiceActivityDetectorEmpty(vad)){
      HANDLE(seg,SherpaOnnxVoiceActivityDetectorFront(vad),SherpaOnnxDestroySpeechSegment);
      if(seg && seg->n>0)speech.push_back({max(0,seg->start/16),min((int)pcm.size()/16,(seg->start+seg->n)/16)});
      SherpaOnnxVoiceActivityDetectorPop(vad);
    }
  };
  for(size_t i=0;i<pcm.size();i+=512){
    SherpaOnnxVoiceActivityDetectorAcceptWaveform(vad,pcm.data()+i,min<size_t>(512,pcm.size()-i));pull();
  }
  SherpaOnnxVoiceActivityDetectorFlush(vad); pull();return speech;
 }
 vector<Word> recognize(const vector<float>& pcm,int a,int b,int &approx) {
  if(b<=a)return {};
  HANDLE(stream,SherpaOnnxCreateOfflineStream(asr),SherpaOnnxDestroyOfflineStream);
  if(!stream)throw runtime_error("识别流初始化失败");
  // Extra context for the frontend, including at the first and last word.
  constexpr int head=400, tail=320;
  vector<float> padded((head+b-a+tail)*16);
  copy(pcm.begin()+a*16,pcm.begin()+b*16,padded.begin()+head*16);
  SherpaOnnxAcceptWaveformOffline(stream.get(),rate,padded.data(),padded.size());
  SherpaOnnxDecodeOfflineStream(asr,stream.get());
  HANDLE(r,SherpaOnnxGetOfflineStreamResult(stream.get()),SherpaOnnxDestroyOfflineRecognizerResult);
  vector<Word> out;
  if(!r)throw runtime_error("识别失败");
  if(!r->tokens_arr || r->count<=0){
    if(r->text&&*r->text){++approx;out.push_back({(a+b)/2,-1,r->text});}
    return out;
  }
  if(!r->timestamps)approx++;
  for(int i=0;i<r->count;++i){
    string tok=r->tokens_arr[i];
    if(tok.empty()||tok.rfind("<|",0)==0)continue;
    if(tok.rfind("▁",0)==0)tok.replace(0,3," ");
    int off=r->timestamps?int(1000*r->timestamps[i]+.5)-head:i*(b-a)/r->count;
    out.push_back({clamp(a+off,a,b-1),-1,tok});
  }
  return out;
 }
 vector<Span> identify(const vector<float>& pcm,int people){
  if(!diar){
   string seg=root+"segment.onnx",emb=root+"embedding.onnx";
   if(!ifstream(seg)||!ifstream(emb))return {};
   SherpaOnnxOfflineSpeakerDiarizationConfig c{};
   c.segmentation.pyannote.model=seg.c_str();c.segmentation.pyannote.window_shift_ratio=.35f;
   c.segmentation.num_threads=2;c.segmentation.provider="cpu";
   c.embedding.model=emb.c_str();c.embedding.num_threads=2;c.embedding.provider="cpu";
   c.clustering.num_clusters=people>0?people:-1;c.clustering.threshold=.73f;
   c.min_duration_on=.22f;c.min_duration_off=.36f;
   diar=SherpaOnnxCreateOfflineSpeakerDiarization(&c);
  }
  if(!diar)return {};
  HANDLE(r,SherpaOnnxOfflineSpeakerDiarizationProcess(diar,pcm.data(),pcm.size()),SherpaOnnxOfflineSpeakerDiarizationDestroyResult);
  if(!r)return {};
  int n=SherpaOnnxOfflineSpeakerDiarizationResultGetNumSegments(r.get());
  if(n<=0)return {};
  HANDLE(arr,SherpaOnnxOfflineSpeakerDiarizationResultSortByStartTime(r.get()),SherpaOnnxOfflineSpeakerDiarizationDestroySegment);
  vector<Span> turns;
  for(int i=0;arr&&i<n;i++){
   auto &s=arr.get()[i];
   int a=max(0,int(s.start*1000)),b=min(int(pcm.size()/16),int(s.end*1000));
   if(b>a)turns.push_back({a,b,s.speaker});
  }
  return turns;
 }
};
}
#include "identity.hpp"
namespace tx {
struct Audio {
 ifstream file;int ch,ms;
 Audio(const string& path,int channels):file(path,ios::binary|ios::ate),ch(channels){
   auto bytes=long(file.tellg());
   if(!file||ch<1||ch>2||bytes<32*ch||bytes%(2*ch)||bytes>long(32)*ch*3600000)
     throw runtime_error("音频须为 1 或 2 声道，时长上限为 60 分钟");
   ms=int(bytes/(32*ch));
 }
 vector<float> read(int a,int b,int track){
   int n=(b-a)*16;vector<float> x(n);
   file.seekg(long(a)*32*ch);
   int16_t buf[8192];
   for(int i=0;i<n;i+=4096){
     int count=min(4096,n-i);
     if(!file.read((char*)buf,count*2*ch))throw runtime_error("录音读取中断");
     for(int j=0;j<count;j++)
       x[i+j]=track<0?(int(buf[2*j])+buf[2*j+1])/65536.f:buf[j*ch+track]/32768.f;
   }
   return x;
 }
 string route(int mode,Engine& engine,bool& recovered){
   if(ch==1)return "mono";
   Stereo stats;
   for(int a=0;a<ms;a+=12000){
     int b=min(ms,a+12000);
     auto x=read(a,b,0),y=read(a,b,1);
     int n=x.size();for(int i=0;i<n;i+=3200)stats.add(x.data()+i,y.data()+i,min(3200,n-i));
   }
   const string normal=stats.route(mode);
   if(normal=="separate")return normal;
   const int side=stats.quietProbe(mode);
   if(side<0)return normal;
   // Inspect only a bounded interval. VAD must confirm the quiet lane while
   // the other lane is actually quiet. Never infer a speaker from gain alone.
   const auto& run=stats.solo[side];
   const int from=max(0,run.bestStart-360),to=min(ms,run.bestStart+min(run.best,6000)+360);
   auto probe=read(from,to,side);
   float peak=0;
   for(float sample:probe)peak=max(peak,abs(sample));
   if(peak<.0009f)return normal;
   for(float& sample:probe)sample*=min(64.f,.8f/peak);
   int voiced=0;
   for(auto v:engine.speech(probe))
     voiced+=max(0,min(run.bestStart+run.best,from+v.b)-max(run.bestStart,from+v.a));
   if(voiced<420)return normal;
   recovered=true;
   return "separate";
 }
};
static int normalize(vector<float>& x,bool recovered=false){
 float peak=0;for(float v:x)peak=max(peak,abs(v));
 if(peak<.00015f)return 0;
 float gain=min(recovered?64.f:12.f,.88f/peak);
 for(float&v:x)v*=gain;
 return 1;
}
static void transcribe(Engine& e,vector<float>&x,const vector<Span>&speech,Result&out,vector<Word>& words,int offset,int channel,int begin,int end,const function<void(int)>&progress){
 int len=x.size()/16;
 for(auto part:windows(begin,end,speech)){
   progress(10+40*(part.a-begin)/(end-begin));
   // Avoid ASR hallucinations in long digital silence between utterances.
   bool empty=true;
   for(int k=part.a*16;k<part.b*16;k++){if(abs(x[k])>.0002f){empty=false;break;}}
   if(empty)continue;
   int a=max(0,part.a-850),b=min(len,part.b+850);
   auto chunk=e.recognize(x,a,b,out.approx);
   vector<Word> own;
   for(auto &w:chunk)if(w.t>=part.a&&w.t<part.b)own.push_back(w);
   appendWindow(words,own,part.a);
 }
 // Retry only speech gaps, including unrecognized tails. Never turn a failed
 // retry into an invented sentence, and flag it for listening.
 vector<Span> gaps;
 for(auto s:speech){
   s.a=max(s.a,begin);s.b=min(s.b,end);if(s.a>=s.b)continue;
   int last=s.a;bool covered=false;auto it=lower_bound(words.begin(),words.end(),s.a-200,[](const Word&w,int t){return w.t<t;});
   for(;it!=words.end()&&it->t<s.b+140;it++){
     if(punctuation(it->str)||it->t<s.a||it->t>=s.b)continue;
     if(it->t-last>=(covered?1450:1100))gaps.push_back({last,it->t});
     covered=true;last=it->t+1;
   }
   if(s.b-last>=(covered?1100:120))gaps.push_back({last,s.b});
 }
 for(auto g:gaps){
   progress(50);
   ++out.retries;
   auto extra=e.recognize(x,max(0,g.a-250),min(len,g.b+250),out.approx);
   
   // Compare only with the original pass, never deduplicate genuine repeated
   // syllables within the retry. Do not insert a duplicate edge syllable.
   const auto original=words.size();
   for(auto w:extra)if(w.t>=begin&&w.t<end&&w.t>=g.a&&w.t<g.b&&!punctuation(w.str)){
     bool dup=any_of(words.begin(),words.begin()+original,[&](const Word &p){return abs(w.t-p.t)<180&&w.str==p.str;});
     if(!dup){words.push_back(w);}
   }
   out.review.push_back({g.a+offset,g.b+offset,channel});
 }
 stable_sort(words.begin(),words.end(),[](auto &a,auto &b){return a.t<b.t;});
 if(words.empty()&&speech.empty())out.review.push_back({offset+begin,offset+end,channel});
}
static void rescore(Engine&e,const vector<float>&x,const vector<Span>&speech,const vector<Span>&voices,
                    vector<Word>&words,Result&out,int offset,int begin,int end,const function<void()>&tick){
 int budget=min(18000,end-begin);bool retried=false;
 for(size_t i=0;i<speech.size();i++){
   int l=speech[i].a,r=speech[i].b;
   while(i+1<speech.size()&&speech[i+1].a-r<720)r=speech[++i].b;
   if(l<begin || r>end || r-l<1800 || r-l>8000 || budget<r-l || l-begin<400)continue;
   auto at=[&](int t){return lower_bound(words.begin(),words.end(),t,[](const Word&w,int v){return w.t<v;});};
   size_t start=at(l-180)-words.begin(),stop=at(r+100)-words.begin();
   if(stop-start<6 || (start&&words[start].t-words[start-1].t<700)||
        (stop<words.size()&&words[stop].t-words[stop-1].t<700))continue;
   int id=words[start].s;
   bool mixed=id<0;
   for(auto v:voices)if(v.a<r && v.b>l && v.s!=id)mixed=true;
   if(mixed)continue;
   budget-=r-l;
   int approx=0;
   tick();auto tight=e.recognize(x,l,r,approx);
   tick();auto wide=e.recognize(x,max(begin,l-360),min(end,r+360),approx);
   if(approx)continue;
   reconcile(words,start,stop,tight,wide,out.review,offset,end);
   // Limit extra work to one short disputed span per window. Remap token
   // times to the input clock and keep the original segmentation and speaker.
   for(size_t j=start+2;j+3<stop;++j){
     if(!disputedPair(words,j,tight,wide))continue;
     out.review.push_back({offset+words[j].t,offset+words[j+2].t,id});
     if(retried||r-l>5000)continue;
     retried=true;
     auto slower=[&](double rate){
       tick();
       int a=max(begin,l-360),b=min(end,r+360);
       vector<float> y;
       for(double t=a*16;t+1<b*16&&t+1<x.size();t+=rate){
         int k=int(t);y.push_back(x[k]+(t-k)*(x[k+1]-x[k]));
       }
       auto seq=e.recognize(y,0,int(y.size()/16),approx);
       for(auto &token:seq)token.t=a+int(token.t*rate);
       return seq;
     };
     auto slow=slower(0.78),mild=slower(0.88);
     if(!approx)confirmPair(words,start,stop,j,slow,mild);
   }
 }
}
static void detectOverlap(Result &out){
 auto &v=out.voices;
 sort(v.begin(),v.end(),[](auto a,auto b){return a.a<b.a;});
 for(size_t i=0;i<v.size();++i)for(size_t j=i+1;j<v.size()&&v[j].a<v[i].b;j++){
    int stop=min(v[i].b,v[j].b);
    if(v[i].s!=v[j].s&&stop-v[j].a>=120)out.overlap.push_back({v[j].a,stop,v[j].s});
 }
}
Result run(const string& dir,const string& path,int channels,int people,int mode,Progress progress){
 if(people<0||people>8||mode<0||mode>2)throw runtime_error("参数错误");
 Audio src(path,channels);Result out;out.ms=src.ms;out.channels=channels;
 progress(1,"加载本地模型");Engine e(dir);
 out.route=src.route(mode==0 && (people==1||people>2)?2:mode,e,out.quietLaneRecovered);
 bool split=out.route=="separate";int tracks=split?2:1;
 Identity identity;int nextLabel=0;map<int,int> ids;
 // In separate mode the channel is the stable identity. In mixed mode, an
 // independent diarization pass never edits or removes recognized text.
 string punctPath=e.root+"punct.onnx";
 SherpaOnnxOfflinePunctuationConfig pc{};
 pc.model.ct_transformer=punctPath.c_str();pc.model.provider="cpu";pc.model.num_threads=2;
 HANDLE(punct,ifstream(punctPath)?SherpaOnnxCreateOfflinePunctuation(&pc):nullptr,SherpaOnnxDestroyOfflinePunctuation);
 Restore restore;
 if(punct)restore=[&](const string&plain){
    HANDLE(t,SherpaOfflinePunctuationAddPunct(punct.get(),plain.c_str()),SherpaOfflinePunctuationFreeText);
    return t?string(t.get()):string();
 };
 for(int track=0;track<tracks;track++){
   int channel=split?track:(out.route=="right"?1:out.route=="mix"?-1:0);
   vector<Word> stream;
   for(int start=0;start<src.ms;){
     int stop=min(src.ms,start+180000);
     if(src.ms-stop<8000)stop=src.ms;
     int lo=max(0,start-900),hi=min(src.ms,stop+900);
     auto x=src.read(lo,hi,channel);
     int base=track*src.ms+start;
     auto report=[&](int portion,string label){progress(3+94LL*(base+(stop-start)*portion/100)/(tracks*src.ms),label);};
     if(split && mode==0){
       // Very low level echoes must not create a second transcript.
       auto y=src.read(lo,hi,1-channel);
       for(int i=0;i<(int)x.size();i+=1600){
          int end=min(i+1600,(int)x.size());
          if(quietCopy(x.data()+i,y.data()+i,end-i))fill(x.begin()+i,x.begin()+end,0.f);
       }
     }
     if(!normalize(x,out.quietLaneRecovered)){start=stop;continue;}
     report(2,"检测人声");auto speech=e.speech(x);
     report(10,split?"分声道转写":"转写连续语音");vector<Word> words;
     transcribe(e,x,speech,out,words,lo,split?channel:-1,start-lo,stop-lo,[&](int p){report(p,split?"分声道转写":"转写连续语音");});
     vector<Span> voices;
     if(split||people==1){voices=speech;for(auto &v:voices)v.s=track;for(auto &w:words)w.s=track;}
     else if(!words.empty()){
       report(52,"分析说话人");
       if(stop-start>=2200 && !speech.empty())voices=e.identify(x,people);
       identity.apply(e.root,x,voices,people,src.ms>188000);
       if(src.ch==1 && people==2)
         refineTails(voices,speech,words,out.review,lo,start-lo,stop-lo);
       assign(words,voices);
       if(src.ch==1 && people==2)flagBrief(words,voices,out.review,lo,stop-lo);
       else bridgeUnknown(words);
       if(voices.empty())out.review.push_back({start,stop,-1});
     }
     if((src.ch==1 && people==2)||split)
       rescore(e,x,speech,voices,words,out,lo,start-lo,stop-lo,[&]{report(60,"复核通话片段");});
     for(auto v:voices){v.a=max(v.a+lo,start);v.b=min(v.b+lo,stop);if(v.b>v.a)out.voices.push_back(v);}
     for(auto &w:words){
       w.t+=lo;
       if(w.s<0&& !voices.empty()){
         if(!out.review.empty()&&out.review.back().s<0&&out.review.back().a<=w.t&&out.review.back().b+300>w.t)
            out.review.back().b=min(stop,max(out.review.back().b,w.t+250));
         else out.review.push_back({w.t,min(stop,w.t+250),-1});
       }
     }
     appendWindow(stream,words,start);
     start=stop;
   }
   // Preserve each channel independently through paragraph construction,
   // including when a sentence straddles the three-minute decoding boundary.
   auto turns=paragraphs(stream,src.ms,restore,&out.restored);
   if(src.ch==1 && people==2)connectFragments(turns,out.voices);
   for(auto &p:turns)out.turns.push_back(std::move(p));
   out.words.insert(out.words.end(),stream.begin(),stream.end());
 }
 stable_sort(out.words.begin(),out.words.end(),[](auto&a,auto&b){return a.t<b.t;});
 if(split){
   vector<Turn> rebuilt;
   for(int side=0;side<2;++side){
     vector<Turn> lane;
     for(auto &t:out.turns)if(t.s==side)lane.push_back(std::move(t));
     connectFragments(lane,out.voices);
     for(auto &t:lane)rebuilt.push_back(std::move(t));
   }
   out.turns.swap(rebuilt);
 }
 stable_sort(out.turns.begin(),out.turns.end(),[](auto&a,auto&b){return a.a<b.a;});
 if(split){
   for(auto&w:out.words)if(!ids.count(w.s))ids[w.s]=nextLabel++;
   for(int i=0;i<2;i++)if(!ids.count(i))ids[i]=nextLabel++;
   for(int i=0;i<2;i++)out.channelSpeaker[i]=ids[i];
   for(auto&w:out.words)w.s=ids[w.s];for(auto&p:out.turns)p.s=ids[p.s];for(auto&v:out.voices)v.s=ids[v.s];
   for(auto&v:out.review)if(v.s>=0)v.s=ids[v.s];
 }
 detectOverlap(out);
 if(!split){
   for(auto v:out.overlap)out.review.push_back(v);
   map<int,int> count;
   int total=0,dominant=0;
   for(auto &w:out.words)if(w.s>=0&&!punctuation(w.str)){
     ++total;dominant=max(dominant,++count[w.s]);
   }
   // A skewed result warrants listening, not automatic reassignment.
   out.imbalanced=(people==2||(people==0&&count.size()==2))&&total>=40&&dominant*100>=95*total;
   if(out.imbalanced){
     for(auto &v:out.voices)if(count[v.s]!=dominant)out.review.push_back(v);
     if(count.size()<2)out.review.push_back({0,src.ms,-1});
   }
 }else{
   for(auto v:out.overlap)out.review.push_back(v);
 }

 sort(out.review.begin(),out.review.end(),[](auto a,auto b){return a.a<b.a;});
 vector<Span> merged;
 for(auto v:out.review){
   if(!merged.empty() && v.a<=merged.back().b && merged.back().s==v.s)
     merged.back().b=max(merged.back().b,v.b);
   else merged.push_back(v);
 }
 out.review.swap(merged);
 progress(100,"整理对话");
#ifdef __ANDROID__
 // Never cache a cancelled or failed decode. The Kotlin owner retires this
 // slot promptly on idle/memory pressure. No streaming state is reused.
 out.asrReused=e.reused;
 cached.store(e.asr,e.root);e.asr=nullptr;
#endif
 return out;
}
}
