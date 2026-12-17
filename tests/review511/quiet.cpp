#include "core.hpp"
#include <cassert>
#include <iostream>
using namespace tx;
static void push(Stereo& v,float l,float r,int count){
 vector<float>a(3200,l),b(3200,r);
 for(int i=0;i<count;i++)v.add(a.data(),b.data(),3200);
}
int main(){
 for(int direction=0;direction<2;direction++){
   Stereo v;push(v,direction?0:.1,direction?.1:0,10);
   push(v,direction?.001:0,direction?0:.001,5);
   assert(v.quietProbe(0)==1-direction);
   assert(v.quietProbe(1)<0 && v.quietProbe(2)<0);
 }
 for(int caseNo=0;caseNo<6;caseNo++){
   Stereo v;
   push(v,.1,caseNo==0?.1:caseNo==1?-.1:0,8);
   if(caseNo==2)push(v,0,.001,2);
   if(caseNo==3)push(v,0,.00001,9);
   if(caseNo==4)push(v,.001,.002,7);
   if(caseNo==5){push(v,0,.001,1);push(v,.1,0,1);push(v,0,.001,1);push(v,.1,0,1);push(v,0,.001,1);}
   assert(v.quietProbe(0)<0);
 }
 std::cout<<"PASS 2 directions, explicit modes; duplicated, inverted, 400 ms tail, dither, weak mixture, scattered clicks rejected\n";
}
