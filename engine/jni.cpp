#include "core.hpp"
#include "resample.hpp"
#include <jni.h>
using namespace std;
extern "C" JNIEXPORT void JNICALL Java_cn_tingxu_lab_Native_releaseIdleModel(JNIEnv*,jobject){
 tx::releaseIdleAsr();
}
static string path(JNIEnv* env,jstring name){
 const char *p=env->GetStringUTFChars(name,nullptr);
 if(!p)throw runtime_error("path");
 string s(p);env->ReleaseStringUTFChars(name,p);return s;
}
static void fail(JNIEnv*e,const char*m){if(!e->ExceptionCheck())e->ThrowNew(e->FindClass("java/io/IOException"),m);}
extern "C" JNIEXPORT void JNICALL Java_cn_tingxu_lab_Native_convert(JNIEnv*e,jobject,jstring a,jstring b,jint rate,jint ch){
 try{tx::resample(path(e,a),path(e,b),rate,ch);}
 catch(const exception&err){fail(e,err.what());}
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_cn_tingxu_lab_Native_analyze(JNIEnv*e,jobject self,jstring dir,jstring file,jint ch,jint people,jint route){
 try{
   auto fn=e->GetMethodID(e->GetObjectClass(self),"progress","(ILjava/lang/String;)Z");
   if(!fn)return nullptr;
   auto result=tx::run(path(e,dir),path(e,file),ch,people,route,[&](int step,const string&label){
     auto str=e->NewStringUTF(label.c_str());
     auto keep=e->CallBooleanMethod(self,fn,step,str);e->DeleteLocalRef(str);
     if(e->ExceptionCheck()||!keep)throw runtime_error("已停止");
   }).json();
   jbyteArray bytes=e->NewByteArray(result.size());
   if(bytes)e->SetByteArrayRegion(bytes,0,result.size(),reinterpret_cast<const jbyte*>(result.data()));
   return bytes;
 }catch(const exception&err){fail(e,err.what());return nullptr;}
}
