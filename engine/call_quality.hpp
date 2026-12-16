#pragma once
#include "core.hpp"
namespace tx {
// Require a unique, time-aligned alternative flanked by the same neighbors.
// Refuse insertions, deletions, non-CJK units, or adjacent edits.
inline bool han(const string& s){
 if(s.size()!=3)return false;
 unsigned c=((s[0]&15)<<12)|((s[1]&63)<<6)|(s[2]&63);
 return c>=0x4e00 && c<=0x9fff;
}
inline string aligned(const vector<Word>& alt, const Word& prev,const Word& word,const Word& next){
 string choice;
 for(size_t i=1;i+1<alt.size();i++){
   if(abs(alt[i].t-word.t)>210 || alt[i-1].str!=prev.str || alt[i+1].str!=next.str ||
      abs(alt[i-1].t-prev.t)>240 || abs(alt[i+1].t-next.t)>240)continue;
   if(!choice.empty())return {};
   choice=alt[i].str;
 }
 return choice;
}
inline int reconcile(vector<Word>& w,size_t first,size_t last,const vector<Word>& tight,
                     const vector<Word>& wide,vector<Span>& review,int off,int end){
 vector<pair<size_t,string>> changes;
 for(size_t i=first+1;i+1<last;i++){
   if(!han(w[i].str)||w[i].s<0||w[i-1].s!=w[i].s||w[i+1].s!=w[i].s)continue;
   auto a=aligned(tight,w[i-1],w[i],w[i+1]),b=aligned(wide,w[i-1],w[i],w[i+1]);
   if(a==b && han(a) && a!=w[i].str){
     changes.push_back({i,a});
   }
 }
 for(auto &p:changes){
   size_t i=p.first;
   w[i].str=p.second;
   review.push_back({off+w[i-1].t,off+min(end,w[i+1].t+250),w[i].s});
 }
 return int(changes.size());
}
// Only consider a disputed character with two stable anchors on each side.
inline bool disputedPair(const vector<Word>& w,size_t i,const vector<Word>& a,const vector<Word>& b){
 for(int k=-2;k<=3;++k)if(w[i+k].s!=w[i].s||!han(w[i+k].str))return false;
 auto x=aligned(a,w[i-1],w[i],w[i+1]),y=aligned(b,w[i-1],w[i],w[i+1]);
 return w[i].s>=0 && han(x)&&han(y)&&x!=y&&x!=w[i].str&&y!=w[i].str;
}
inline bool confirmPair(vector<Word>& w,size_t first,size_t last,size_t i,
                        const vector<Word>& a,const vector<Word>& b){
 if(i<first+2||i+3>=last||a.size()!=last-first||b.size()!=a.size())return false;
 for(size_t j=first;j<last;++j){
   auto &x=a[j-first],&y=b[j-first];
   if(w[j].s!=w[i].s||x.str!=y.str||abs(x.t-w[j].t)>210||abs(y.t-w[j].t)>210)return false;
   if(j==i||j==i+1){
     if(!han(x.str)||x.str==w[j].str)return false;
   }else if(x.str!=w[j].str)return false;
 }
 w[i].str=a[i-first].str;w[i+1].str=a[i+1-first].str;
 return true;
}
// Only an abrupt, weakly supported turn inside another speaker's flow is
// unresolved. Keep the samples and their individual timestamps available.
inline void flagBrief(vector<Word>& words,const vector<Span>& voices,vector<Span>& review,int off,int end){
 for(size_t i=0;i<words.size();){
   size_t j=i+1;
   while(j<words.size()&&words[j].s==words[i].s)++j;
   int id=words[i].s;
   if(id>=0 && i && j<words.size() && j-i<=3 && words[i-1].s>=0 &&
       words[j].s==words[i-1].s && words[j-1].t-words[i].t<=600){
     int a=words[i].t,b=min(end,words[j-1].t+180);
     bool support=false,other=false;
     for(auto v:voices){
       if(v.a>=b)break;
       if(v.b<=a)continue;
       if(v.s==id&&v.b-v.a>=300)support=true;
       if(v.s!=id&&v.s>=0)other=true;
     }
     if(!support||other){
       review.push_back({off+a,off+b,-1});
       for(size_t k=i;k<j;++k)words[k].s=-1;
     }
   }
   i=j;
 }
}
}
namespace tx {
// Repair only a short, trailing fragment. Never bridge a known intervention
// from another person, a long silence, or overlapping channel activity.
inline void connectFragments(vector<Turn>& turns,const vector<Span>& voices){
 vector<Turn> joined;
 for(auto &t:turns){
   if(!joined.empty()&&t.s>=0&&t.s==joined.back().s){
     Turn &p=joined.back();
     const int gap=t.a-p.b;
     bool link=gap>=1750 && gap<=2950 && t.b-p.a<=30000 &&
          (p.b-p.a<1900||t.b-t.a<1900) && !ends(p.text,"？") && !ends(p.text,"！");
     if(link)for(auto v:voices)
       if(v.s!=t.s&&v.b>p.b&&v.a<t.a){link=false;break;}
     if(link){p.text+=t.text;p.b=t.b;continue;}
   }
   joined.push_back(std::move(t));
 }
 turns.swap(joined);
}
}
