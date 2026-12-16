package cn.tingxu.lab.devicecheck;
import android.app.*;
import android.content.Context;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import cn.tingxu.lab.*;

// No Activity, UI idle, permission dialog or focus required during inference.
// This instrumentation targets the installed APK; it does not package a second engine.
public class RealDevice extends Instrumentation {
    private File dir,models;
    private Context target;
    private void log(String s){
        Bundle b=new Bundle();b.putString("stream","\nTX "+s+"\n");sendStatus(1,b);
    }
    public void onCreate(Bundle args){super.onCreate(args);start();}
    static void require(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static void copy(Context ctx,String asset,File f)throws Exception{
        try(InputStream in=ctx.getAssets().open(asset);OutputStream out=new FileOutputStream(f)){
            byte[] b=new byte[131072];int n;
            while((n=in.read(b))!=-1)out.write(b,0,n);
        }
    }
    static void clean(File f){
        if(f==null)return;
        File[] children=f.listFiles();
        if(children!=null)for(File child:children)clean(child);
        f.delete();
    }
    String roundTrip(JSONObject d,boolean json)throws Exception{
        File f=new File(dir,json?"readback.json":"readback.txt");
        byte[] bytes=Exporter.INSTANCE.render(d,json).getBytes(StandardCharsets.UTF_8);
        Files.write(f.toPath(),bytes);
        byte[] back=Files.readAllBytes(f.toPath());
        require(Arrays.equals(bytes,back),"export bytes");
        return new String(back,StandardCharsets.UTF_8);
    }
    void runCase(String name,int people,String route,int count)throws Exception{
        long begin=SystemClock.elapsedRealtime();
        log("START "+name);
        File input=new File(dir,name),temp=new File(dir,"decode.src"),pcm=new File(dir,"converted.pcm");
        copy(getContext(),name,input);
        Native engine=new Native((progress,label)->true);
        int ch=Decode.INSTANCE.unpack(target,Uri.fromFile(input),temp,pcm,engine);
        JSONObject original=new JSONObject(new String(engine.analyze(models.getPath(),pcm.getPath(),ch,people,0),StandardCharsets.UTF_8));
        JSONObject d=new JSONObject(roundTrip(original,true));
        String txt=roundTrip(original,false);
        JSONArray turns=d.getJSONArray("turns"),tokens=d.getJSONArray("tokens");
        String raw=d.getString("raw");
        require(raw.equals(original.getString("raw"))&&!raw.isEmpty(),"raw readback");
        require(route.equals(d.getString("route")),"route");
        Set<Integer> ids=new HashSet<>();
        int prev=-1,pos=0;
        for(int i=0;i<turns.length();i++){
            JSONObject t=turns.getJSONObject(i);
            int a=t.getInt("start"),b=t.getInt("end"),s=t.getInt("speaker");
            require(a>=0&&a>=prev&&b>a&&b<=d.getInt("durationMs"),"bounds");
            prev=a;if(s>=0)ids.add(s);
            String words=t.getString("text");int index=txt.indexOf(words,pos);
            require(index>=0,"txt readback");pos=index+words.length();
        }
        require(ids.size()==count,"speaker count");
        if(route.equals("separate")){
            JSONArray tracks=d.getJSONArray("rawTracks");
            StringBuilder[] parts={new StringBuilder(),new StringBuilder()};
            for(int i=0;i<tokens.length();i++){
                JSONArray t=tokens.getJSONArray(i);parts[t.getInt(1)].append(t.getString(2));
            }
            for(int i=0;i<2;i++){
                JSONObject track=tracks.getJSONObject(i);
                require(track.getInt("speaker")==i&&track.getInt("channel")==i&&
                    parts[i].length()>0&&parts[i].toString().equals(track.getString("text")),"track data");
            }
            require(raw.equals(parts[0]+"\n"+parts[1]),"interleaving");
            if(name.equals("stereo-known.wav")){
                require(parts[0].toString().endsWith("来取")&&parts[1].toString().startsWith("请把红色"),"different tracks");
            }else for(StringBuilder t:parts)require(t.toString().contains("时间早上"),"track content");
            if(!name.equals("stereo.m4a"))require(d.getJSONArray("overlap").length()>0&&d.getJSONArray("review").length()>0,"review");
        }
        if(name.equals("dual-mono.wav")){
            require(turns.length()==4,"turn count");
            for(int i=0;i<4;i++)require(turns.getJSONObject(i).getInt("speaker")==i%2,"A/B/A/B");
            require(turns.getJSONObject(0).getString("text").endsWith("周三下午来取。")&&
                turns.getJSONObject(1).getString("text").startsWith("请把"),"tail assignment");
            require(d.getJSONArray("review").length()>0,"boundary review");
            require(raw.contains("雨伞")&&raw.contains("值班"),"ASR regression");
        }
        if(name.equals("mandarin.wav")||name.equals("mono.mp3"))
            require(raw.equals("开放时间早上九点至下午五点")&&turns.length()==1&&
                turns.getJSONObject(0).getString("text").equals(raw+"。"),"mandarin");
        log("PASS "+name+" turns="+turns.length()+" route="+route+" txt+json=ok costMs="+(SystemClock.elapsedRealtime()-begin));
    }
    public void onStart(){
        int passed=0;
        String[] names={"mandarin.wav","mono.mp3","stereo.m4a","overlap.wav","group.wav","dual-mono.wav","stereo-known.wav"};
        int[] people={1,1,2,2,0,2,2},counts={1,1,2,2,4,2,2};
        try{
            target=getTargetContext();
            log("STEP headless-init");
            dir=Files.createTempDirectory(target.getCacheDir().toPath(),"check-").toFile();
            models=new File(dir,"models");require(models.mkdir(),"models");
            for(String f:target.getAssets().list("models"))copy(target,"models/"+f,new File(models,f));
            for(int i=0;i<names.length;i++){
                try{runCase(names[i],people[i],i==2||i==3||i==6?"separate":"mono",counts[i]);passed++;}
                catch(Throwable t){log("FAIL "+names[i]+" "+android.util.Log.getStackTraceString(t));}
            }
        }catch(Throwable t){log("ABORT "+android.util.Log.getStackTraceString(t));}
        finally{
            clean(dir);
            Bundle b=new Bundle();b.putString("stream","\nTX SUMMARY "+passed+"/"+names.length+"\n");
            finish(passed==names.length?Activity.RESULT_OK:Activity.RESULT_CANCELED,b);
        }
    }
}
