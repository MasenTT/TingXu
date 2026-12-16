#include "core.hpp"
#include <cassert>
#include <iostream>
using namespace tx;
int main(){
 for(string tail:{"出发","好的","收到","不是","明白","再见"}){
  vector<Span> v{{0,3200,0},{3200,3800,1},{4600,7000,1}},review;
  vector<Word> w{{3010,-1,"就"},{3230,-1,tail.substr(0,3)},{3470,-1,tail.substr(3)},{4510,-1,"请"}};
  refineTails(v,{{0,3820},{4500,7000}},w,review,0,0,7000);
  assign(w,v);assert(w[1].s==(tail=="出发"?0:1)&&w[2].s==w[1].s&&w[3].s==1);
  assert(review.size()==1);
 }
 for(int mode=0;mode<5;++mode){
  vector<Span> v{{0,3200,0},{3200,3800,1},{4600,7000,1}},review,speech{{0,3800}};
  vector<Word> w{{3010,-1,"就"},{3230,-1,"出"},{3470,-1,"发"},{4510,-1,"请"}};
  if(mode==0)v[0].b=3300;
  if(mode==1)speech={{0,3000},{3200,3800}};
  if(mode==2)v[2].a=3900;
  if(mode==3)v[2].s=0;
  if(mode==4){w.erase(w.begin()+2);w[1].str="嗯";}
  refineTails(v,speech,w,review,0,0,7000);assert(v[1].s==1);
 }
 Result r;r.route="separate";r.channelSpeaker[0]=1;r.channelSpeaker[1]=0;
 r.words={{30,0,"甲"},{40,1,"丙"},{50,0,"乙"}};
 assert(r.json().find("\"raw\":\"甲\\n乙\"")==string::npos);
 assert(r.json().find("\"raw\":\"甲乙\\n丙\"")!=string::npos);
 assert(r.json().find("\"speaker\":0,\"channel\":1")!=string::npos);
 std::cout<<"PASS 11 boundary scenarios and right-channel-first JSON mapping\n";
}
