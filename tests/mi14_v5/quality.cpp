#include "call_quality.hpp"
#include <cassert>
#include <iostream>
using namespace tx;
int main(){
 vector<Word> src={{0,0,"清"},{200,0,"晨"},{400,0,"出"},{600,0,"发"},{800,0,"回"},{1000,0,"家"}};
 auto u=src,v=src;u[2].str="初";v[2].str="除";
 assert(disputedPair(src,2,u,v));
 u[2].str="准";u[3].str="备";v=u;
 for(int k=0;k<6;k++){
   auto base=src,alt=v;
   if(k==1)alt[2].str="新";
   if(k==2)alt.pop_back();
   if(k==3)alt[3].t+=300;
   if(k==4)base[3].s=1;
   if(k==5)base[5].str="去";
   auto before=join(base);
   assert(confirmPair(base,0,6,2,u,alt)==(k==0));
   assert(join(base)==(k==0?"清晨准备回家":before));
 }
 vector<Word> original={{100,1,"春"},{300,1,"填"},{500,1,"到"}};
 auto a=original,b=original;a[1].str=b[1].str="天";b[1].t=420;
 vector<Span> q;
 auto w=original;
 assert(reconcile(w,0,3,a,b,q,0,1000)==1&&join(w)=="春天到"&&q.size()==1);
 for(int test=0;test<6;++test){
   w=original;auto z=b;
   if(test==0)z[1].str="田";
   if(test==1)z[1].t=530;
   if(test==2)z[0].str="秋";
   if(test==3)w[0].s=0;
   if(test==4)w[1].s=-1;
   if(test==5)z.erase(z.begin()+1);
   assert(!reconcile(w,0,3,a,z,q,0,1000));
 }
 for(int test=0;test<3;test++){
   w=original;w[1].s=0;w[1].str="嗯";q.clear();
   vector<Span> v={{0,200,1},{200,test==1?340:500,0},{500,700,1}};
   if(test==2)v[0].b=450;
   auto s=join(w);flagBrief(w,v,q,0,700);
   assert(join(w)==s&&w[1].s==(test==0?0:-1)&&q.size()==(test==0?0:1));
 }
 for(int test=0;test<5;test++){
   vector<Turn> turns={{0,1600,0,"出发。"},{3650,4900,0,"一起。"}};
   vector<Span> v;
   if(test==1)turns[1].s=1;
   if(test==2)v.push_back({2000,3000,1});
   if(test==3)turns[1].a=4750;
   if(test==4)turns[0].text="出发？";
   connectFragments(turns,v);
   assert(turns.size()==(test==0?1:2));
   if(test==0)assert(turns[0].text=="出发。一起。"&&turns[0].b==4900);
 }
 std::cout<<"PASS correction + 6 rejection cases, 3 short reply cases, 5 fragment cases\n";
}
