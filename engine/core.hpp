#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <functional>
#include <map>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <vector>
#include <string>
#include <set>
namespace tx {
using namespace std;
constexpr int rate=16000;
struct Span { int a,b,s=0; };
struct Word { int t,s; string str; };
struct Turn { int a,b,s; string text; };
// Evidence of a quiet but independent lane, not just a low total energy.
// Require a contiguous run so that isolated clicks and short echo tails do
// not turn a single-channel recording into a made-up second participant.
struct SoloRun {
  int start=0,run=0,best=0,bestStart=0;
  void add(bool own,int at,int duration){
    if(!own){run=0;return;}
    if(!run)start=at;
    run+=duration;
    if(run>best){best=run;bestStart=start;}
  }
};
struct Stereo {
  SoloRun solo[2];
  int elapsed=0;
  int l=0,r=0,active=0;
  double xx=0,yy=0,xy=0;
  void add(const float *x,const float *y,int n) {
    double a=0,b=0;
    for(int i=0;i<n;i++){a+=x[i]*x[i]; b+=y[i]*y[i];xy+=x[i]*y[i];}
    xx+=a;yy+=b;
    const int ms=n/16;
    // ≈ -71 dBFS. This is a *probe* criterion, never sufficient to split.
    solo[0].add(a>n*8e-8 && a>20*b,elapsed,ms);
    solo[1].add(b>n*8e-8 && b>20*a,elapsed,ms);
    elapsed+=ms;
    if(max(a,b)<n*0.000022) return;
    active++; l+=a>8*b; r+=b>8*a;
  }
  double corr()const{return xy/sqrt(max(1e-14,xx*yy));}
  int quietProbe(int mode)const{
    if(mode!=0 || abs(corr())>=.42 || min(xx,yy)>.05*max(xx,yy))return -1;
    int side=xx<yy?0:1;
    if(solo[side].best<600 || solo[1-side].best<600)return -1;
    return side;
  }
  string route(int mode)const{
    if (mode==1) return "separate";
    if (mode==0 && abs(corr())<.55 && l>=3 && r>=3 && (l+r)>.46*active) return "separate";
    if (abs(corr())>.90 || min(xx,yy)<0.001*max(xx,yy)) return xx>=yy?"left":"right";
    return "mix";
  }
};
inline bool punctuation(const string& s){
 return !s.empty() && string("，。！？、：；,.!?;:…").find(s)!=string::npos;
}
inline string join(const vector<Word>& words) {
 string text;for(auto &w:words) text+=w.str;return text;
}
// Use speech boundaries when available. The adjoining recognition windows overlap,
// but exactly one side owns each instant on the recording timeline.
inline vector<Span> windows(int a,int b,const vector<Span>& speech) {
 vector<Span> out;
 while(b-a>21000){
   int cut=a+18000,best=0;
   for(size_t i=1;i<speech.size();++i){
     int end=speech[i-1].b, start=speech[i].a;
     if(start<end) continue;
     int mid=(end+start)/2;
     if(mid>a+10500 && mid<a+20500 && start-end>best){cut=mid;best=start-end;}
   }
   out.push_back({a,cut}); a=cut;
 }
 if(b>a)out.push_back({a,b});
 return out;
}
inline void appendWindow(vector<Word>& dst,const vector<Word>& src,int cut){
 size_t skip=0;
 for(size_t n=1;n<=min<size_t>({12,dst.size(),src.size()});n++){
   bool same=true;
   for(size_t k=0;k<n;k++){
     const auto &x=dst[dst.size()-n+k], &y=src[k];
     if(x.str!=y.str||abs(x.t-y.t)>280||x.t<cut-350){same=false;break;}
   }
   if(same && (n>=2 || (src[0].t-dst.back().t<55))) skip=n;
 }
 dst.insert(dst.end(),src.begin()+skip,src.end());
}
inline void assign(vector<Word>& words,const vector<Span>& turns){
 // Simultaneous mono voices have no isolated track. Keep a stable main label
 // and store all overlap ranges separately. Never create duplicate ASR text.
 int prev=-1;size_t from=0;
 for(auto &w:words){
   while(from<turns.size() && turns[from].b<w.t-530) from++;
   int nearest=531,id=-1; bool keep=false;
   for(size_t k=from;k<turns.size()&&turns[k].a<=w.t+530;k++){
     auto &t=turns[k]; int d=max({0,t.a-w.t,w.t-t.b});
     if(d==0&&prev==t.s)keep=true;
     if(d<nearest){nearest=d;id=t.s;}
   }
   w.s=(keep||punctuation(w.str))&&prev>=0?prev:id;
   prev=w.s;
 }
}
#include "reading.hpp"
// Keep weak independent speech even during loud speech on the other track.
// Suppress only very quiet, highly correlated copies of the dominant track.
inline bool quietCopy(const float *x,const float *y,int n){
 double a=0,b=0,c=0;
 for(int i=0;i<n;i++){a+=x[i]*x[i];b+=y[i]*y[i];c+=x[i]*y[i];}
 return a*160<b && a<n*.00004 && a>0 && c*c>.81*a*b;
}
inline void bridgeUnknown(vector<Word>&w){
 for(size_t i=1;i+1<w.size();i++){
   if(w[i].s<0 && w[i-1].s>=0 && w[i-1].s==w[i+1].s &&
      w[i+1].t-w[i-1].t<=1550)w[i].s=w[i-1].s;
 }
}
// A cluster can flip just before the end of a continuous utterance.
// Require agreement of VAD, a following pause and a second interval from
// that new cluster. Never infer from text alone or reassign overlaps.
inline void refineTails(vector<Span>& v,const vector<Span>& speech,const vector<Word>& words,
                        vector<Span>& review,int offset,int begin,int end){
 static const set<string> replies={"嗯","哦","好","对","是","行","啊","喂","嗯嗯","好的","好吧","好啊",
   "是的","对啊","对的","没错","可以","行啊","行吧","明白","收到","知道了","可以的","谢谢","不用","没有","不是","不行","再见","拜拜"};
 for(size_t i=1;i+1<v.size();++i){
   auto &a=v[i-1],&b=v[i],&c=v[i+1];
   if(a.s<0||b.s<0||a.s==b.s||b.s!=c.s||a.b>b.a||b.a-a.b>60||
      a.b-a.a<1500||b.b-b.a>800||c.a-b.b<520||c.b-c.a<900||
      b.a<begin||c.a>=end)continue;
   bool continuous=false;
   for(auto g:speech)if(g.a<=b.a-550&&abs(g.b-b.b)<=160&&g.b<c.a-350)continuous=true;
   if(!continuous)continue;
   bool concurrent=false;
   for(size_t j=0;j<i-1;++j)if(v[j].b>b.a-300)concurrent=true;
   if(concurrent)continue;
   auto at=[&](int t){return lower_bound(words.begin(),words.end(),t,[](const Word&w,int time){return w.t<time;});};
   auto first=at(b.a),after=at(b.b);
   if(first==words.begin()||first==after||after==words.end()||
      first->t-(first-1)->t>300||after->t-(after-1)->t<780||
      abs(after->t-c.a)>300||after-first>4)continue;
   review.push_back({offset+max(begin,b.a-320),offset+min(end,c.a+250),-1});
   string suffix;
   for(auto it=first;it!=after;++it)if(!punctuation(it->str))suffix+=it->str;
   if(after-first<2||suffix.empty()||replies.count(suffix)||punctuation((first-1)->str))continue;
   b.s=a.s;
 }
}
inline string quotedText(const string &s) {
 string out="\"";
 for(unsigned char c:s){if(c=='"'||c=='\\')out+='\\';if(c=='\n')out+="\\n";else if(c>=32)out+=c;else out+=" ";}
 return out+"\"";
}
struct Result{
 int ms=0,channels=0,retries=0,approx=0;
 string route;
 int channelSpeaker[2]={0,1};
 bool imbalanced=false,quietLaneRecovered=false,asrReused=false;int restored=0;
 vector<Word> words;
 vector<Span> voices,review,overlap;
 vector<Turn> turns;
 string json()const{
  ostringstream o;o<<"{\"durationMs\":"<<ms<<",\"channels\":"<<channels<<",\"route\":"<<quotedText(route)
   <<",\"asrReused\":"<<(asrReused?"true":"false")
   <<",\"quietLaneRecovered\":"<<(quietLaneRecovered?"true":"false")
   <<",\"speakerImbalance\":"<<(imbalanced?"true":"false")<<",\"modelPunctuatedTurns\":"<<restored
   <<",\"retries\":"<<retries<<",\"approximateWindows\":"<<approx<<",\"raw\":";
  if(route=="separate"){
    string tracks[2];
    for(const auto &w:words)tracks[w.s]+=w.str;
    string raw=tracks[0];
    if(!raw.empty()&&!tracks[1].empty())raw+="\n";
    o<<quotedText(raw+tracks[1])<<",\"rawTracks\":[";
    for(int id=0;id<2;++id){
      if(id)o<<',';
      o<<"{\"speaker\":"<<id<<",\"channel\":"<<(channelSpeaker[0]==id?0:1)
       <<",\"text\":"<<quotedText(tracks[id])<<'}';
    }
    o<<']';
  }else o<<quotedText(join(words));
  auto spans=[&](const char *k,const vector<Span>& v){
   o<<",\""<<k<<"\":[";bool first=true;for(auto &s:v){if(!first)o<<',';first=false;o<<'['<<s.a<<','<<s.b<<','<<s.s<<']';}o<<']';};
  spans("speakers",voices);spans("review",review);spans("overlap",overlap);
  o<<",\"turns\":[";bool first=true;
  for(auto &p:turns){if(!first)o<<',';first=false;
    o<<"{\"start\":"<<p.a<<",\"end\":"<<p.b<<",\"speaker\":"<<p.s<<",\"text\":"<<quotedText(p.text)<<"}";}
  o<<"],\"tokens\":[";first=true;for(auto &w:words){if(!first)o<<',';first=false;o<<"["<<w.t<<","<<w.s<<","<<quotedText(w.str)<<"]";}
  return o.str()+"]}";
 }
};
// Only the model is retained; no streams, VAD, diarization or speaker profiles.
void releaseIdleAsr();
using Progress=function<void(int,const string&)>;
Result run(const string &models,const string &pcm,int channels,int people,int mode,Progress progress);
}
