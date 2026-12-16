// Included inside namespace tx, after Word and Turn definitions.
// Only insert punctuation at token boundaries. Never rewrite recognized words.
inline bool ends(const string &s,const string &tail) {
 return s.size()>=tail.size() && s.compare(s.size()-tail.size(),tail.size(),tail)==0;
}
inline bool numberToken(const string &s) {
 return !s.empty() && (s.find_first_not_of("0123456789")==string::npos ||
  string("零〇一二两三四五六七八九十百千万亿").find(s)!=string::npos);
}
inline bool linked(const string &l,const string &r){
 if(l.empty()||r.empty())return true;
 if(l=="到"||l=="至"||l=="从"||l=="第"||l=="每"||l=="于"||l=="在"||
    l=="的"||l=="和"||l=="为"||l=="跟"||l=="把"||l=="被"||l=="让"||
    r=="至"||r=="的"||r=="了"||r=="吗"||r=="呢"||r=="吧")return true;
 const string units="年月日号周天点时分秒元角块万亿个次人公里岁折成倍%％";
 if(numberToken(l)&&(numberToken(r)||units.find(r)!=string::npos||r=="到"))return true;
 if(numberToken(r)&&(units.find(l)!=string::npos||l=="上"||l=="午"||l=="晚"))return true;
 static const set<string> pairs={"上午","下午","中午","早上","晚上","今天","明天","昨天","时间",
   "开放","分钟","小时","电话","微信","我们","你们","他们","这个","那个","可以","已经",
   "因为","所以","如果","但是","然后","现在","需要","不是","就是","没有","一起","时候","问题"};
 return pairs.count(l+r)>0;
}
inline string ending(const string &s){
 if(s.empty())return "";
 for(auto p:{"。","，","？","！","、","；","：","…",".",",","?","!",":",";"})if(ends(s,p))return "";
 return ends(s,"吗")||ends(s,"呢")||ends(s,"是不是")||ends(s,"行不行")||ends(s,"好不好")?"？":"。";
}
using Restore=function<string(const string&)>;
// Accept model output only when the entire input can be reconstructed byte
// for byte, and refuse punctuation inside protected expressions.
inline string modelReading(const vector<Word>&w,size_t a,size_t b,const Restore&restore){
 if(!restore)return {};
 string plain;
 for(size_t i=a;i<b;i++)plain+=w[i].str;
 string text=restore(plain),out;
 size_t p=0;
 for(size_t i=a;i<b;i++){
   const auto &s=w[i].str;
   if(text.compare(p,s.size(),s)!=0)return {};
   out+=s;p+=s.size();
   for(string mark:{"，","。","？","！","；","、"}){
     if(text.compare(p,mark.size(),mark)!=0)continue;
     if(i+1<b&&w[i+1].str==mark)break;
     if(!punctuation(s)&&(i+1==b||!linked(s,w[i+1].str)))out+=mark;
     p+=mark.size();break;
   }
 }
 if(p!=text.size()||out==plain)return {};
 return out+ending(out);
}
inline vector<Turn> paragraphs(const vector<Word>& words,int duration,const Restore&restore={},int* restored=nullptr){
 vector<Turn> out;
 for(size_t a=0;a<words.size();){
   size_t b=a+1,soft=0;
   while(b<words.size() && words[b].s==words[a].s){
     auto &prev=words[b-1],&next=words[b];
     int gap=next.t-prev.t,age=next.t-words[a].t;
     bool safe=!linked(prev.str,next.str)&&!punctuation(next.str);
     if(gap>=3000||(safe&&gap>=2100))break;
     if(safe&&age>=12000&&(gap>=620||punctuation(prev.str)))soft=b;
     if(age>=30000&&soft){b=soft;break;}
     if((age>=40000&&safe)||b-a>=220)break;
     ++b;
   }
   string text=modelReading(words,a,b,restore);
   if(!text.empty()&&restored)++*restored;
   if(text.empty()){
     size_t clause=a;
     for(size_t i=a;i<b;i++){
       auto &w=words[i];
       if(i>a && !punctuation(w.str) && !punctuation(words[i-1].str) &&
           !linked(words[i-1].str,w.str)){
         int gap=w.t-words[i-1].t;
         bool transition=i+1<b && (w.str+words[i+1].str=="然后"||
              w.str+words[i+1].str=="但是"||w.str+words[i+1].str=="所以");
         if(gap>=1050 || (i-clause>=5 && b-i>=2 && (gap>=680 || (gap>=350&&transition)))){
           text+=gap>=1050?ending(text):"，";clause=i;
         }
       }
       text+=w.str;
       if(punctuation(w.str))clause=i+1;
     }
     text+=ending(text);
   }
   int stop=min(duration,words[b-1].t+230);
   if(b<words.size())stop=min(stop,max(words[b-1].t+1,words[b].t));
   out.push_back({words[a].t,stop,words[a].s,text});a=b;
 }
 return out;
}
