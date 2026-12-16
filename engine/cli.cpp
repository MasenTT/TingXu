#include "core.hpp"
#include <iostream>
int main(int argc,char**argv){
 if(argc!=6){std::cerr<<"tingxu MODEL_DIR PCM16LE_16000 CHANNELS SPEAKERS(0=auto) MODE(0=auto,1=separate,2=mix)\\n";return 2;}
 try{
 auto r=tx::run(argv[1],argv[2],std::stoi(argv[3]),std::stoi(argv[4]),std::stoi(argv[5]),[](int n,const std::string &s){std::cerr<<n<<"% "<<s<<std::endl;});
 std::cout<<r.json()<<std::endl;
 }catch(const std::exception&e){std::cerr<<e.what()<<std::endl;return 1;}
}
