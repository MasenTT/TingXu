#include "core.hpp"
#include "resample.hpp"
#include <iostream>
#include <cassert>
using namespace tx;
int main(){
 float x[]={.15,.13,.17,-.18},y[]={-.15,-.13,-.17,.18},zero[4]={};
 Stereo s;
 for(int i=0;i<9;++i){s.add(x,zero,4);s.add(zero,x,4);}
 assert(s.route(0)=="separate");assert(s.route(2)=="mix");
 for(int i:{1,2,3}){
  Stereo mir;mir.add(x,i==1?x:i==2?y:zero,4);
  assert(mir.route(0)=="left");
 }
 Stereo single; single.add(zero,x,4);assert(single.route(0)=="right");
 vector<Span> v{{0,1700,0},{900,1400,1},{1900,3000,1}};
 vector<Word>w{{100,-1,"这"},{1000,-1,"句话"},{1300,-1,"完整"},{2000,-1,"好"},{4300,-1,"下一句"}};
 string saved=join(w);assign(w,v);
 assert(join(w)==saved);assert(w[1].s==0&&w[2].s==0&&w[3].s==1&&w[4].s==-1);
 auto turns=paragraphs(w,4700);assert(turns.size()==3);assert(turns.front().text.find("完整")!=string::npos);
 vector<Word> q{{500,-1,"测"},{600,-1,"试"}};
 appendWindow(q,{{650,-1,"测"},{680,-1,"试"},{940,-1,"好"}},620);
 assert(join(q)=="测试好");appendWindow(q,{{1300,-1,"好"}},1100);assert(join(q)=="测试好好");
 for(int len:{400,21000,21001,35999,180000,3600000}){
  auto parts=windows(0,len,{{120,14200},{16500,18000}});
  int next=0;
  for(auto p:parts){assert(p.a==next&&p.b>p.a&&p.b-p.a<=21000);next=p.b;}
  assert(next==len);
 }
 vector<Word> day{{680,0,"开"},{920,0,"放"},{1280,0,"时"},{1520,0,"间"},{1880,0,"早"},{2120,0,"上"},{2540,0,"九"},{2840,0,"点"},{3260,0,"至"},{3920,0,"下"},{4220,0,"午"},{4580,0,"五"},{4760,0,"点"}};
 auto d=paragraphs(day,5592);assert(d.size()==1&&d[0].text=="开放时间早上九点至下午五点。");
 assert(join(day)=="开放时间早上九点至下午五点");
 assert(paragraphs(day,5592,[](auto){return "篡改的文字";})[0].text==d[0].text);
 assert(paragraphs(day,5592,[](auto){return "开放时间早上九点至，下午五点。";})[0].text==d[0].text);
 assert(paragraphs({{0,0,"好"},{200,0,"吗"}},500)[0].text=="好吗？");
 assert(paragraphs({{0,0,"好"},{220,0,"！"}},500)[0].text=="好！");
 assert(paragraphs({{0,0,"好"},{200,1,"嗯"},{500,0,"好"}},700).size()==3);
 vector<Word> mid{{100,1,"我"},{780,-1,"们"},{1400,1,"去"}};
 bridgeUnknown(mid);assert(mid[1].s==1);
 float weak[]={.00015,.00013,.00017,-.00018},other[]={.00015,-.00013,-.00017,-.00018};
 assert(quietCopy(weak,x,4)&&!quietCopy(other,x,4));
 assert(quotedText("a\"b\\c")=="\"a\\\"b\\\\c\"");
 std::cout<<"channel, segmentation, overlap, repeat, continuity and JSON checks OK\n";
}
