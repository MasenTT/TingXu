package cn.tingxu.lab.devicecheck;
import android.app.*;
import android.content.Intent;
import android.os.*;
import android.net.Uri;
import android.widget.*;
import android.view.*;
import android.media.MediaPlayer;
import java.lang.reflect.*;
import java.io.*;
import java.util.*;
import org.json.*;

public class RealDevice extends Instrumentation {
    volatile Activity app;
    final java.util.concurrent.CountDownLatch resumed=new java.util.concurrent.CountDownLatch(1);
    @Override public void callActivityOnResume(Activity a){
        super.callActivityOnResume(a);
        if(a.getClass().getName().equals("cn.tingxu.lab.MainActivity")){
            app=a;
            resumed.countDown();
        }
    }
    volatile int passed=0;
    private volatile String stage="init";
    private final java.util.concurrent.atomic.AtomicBoolean done=new java.util.concurrent.atomic.AtomicBoolean();
    private void mark(String message){stage=message;emit("STEP "+message);}
    private static String stack(Throwable t){return android.util.Log.getStackTraceString(t);}
    private void guard(){
        Thread w=new Thread(()->{
            long since=SystemClock.elapsedRealtime();
            String prev="";
            while(!done.get()){
                SystemClock.sleep(4000);
                if(done.get())return;
                String s=stage;
                if(!s.equals(prev)){since=SystemClock.elapsedRealtime();prev=s;}
                long time=SystemClock.elapsedRealtime()-since;
                int limit=s.startsWith("inference") ? 320000 : 50000;
                if(time<limit)continue;
                if(!done.compareAndSet(false,true))return;
                StringBuilder st=new StringBuilder();
                for(StackTraceElement f:Looper.getMainLooper().getThread().getStackTrace()){st.append(f).append("\n");if(st.length()>1600)break;}
                Bundle b=new Bundle();b.putString("stream","\nTX TIMEOUT "+s+"\n"+st.toString());
                finish(Activity.RESULT_CANCELED,b);
                return;
            }
        },"tingxu-selfcheck-watchdog");
        w.setDaemon(true);w.start();
    }
    public void onCreate(Bundle args){super.onCreate(args);mark("runner-created");start();}
    interface Step { void run() throws Exception; }
    void main(Step s)throws Exception{
        Throwable[] fault={null};
        runOnMainSync(()->{try{s.run();}catch(Throwable t){fault[0]=t;}});
        if(fault[0]!=null)throw new Exception(fault[0]);
    }
    Object field(String n)throws Exception{
        Field f=app.getClass().getDeclaredField(n); f.setAccessible(true);return f.get(app);
    }
    void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    void emit(String msg){
        Bundle b=new Bundle(); b.putString("stream","\nTX "+msg+"\n");sendStatus(1,b);
    }
    void runCase(String name,int people,int expected,String mode)throws Exception{
        mark("fixture "+name);emit("START "+name);
        File tmp=File.createTempFile("txcheck-",name,getTargetContext().getCacheDir());
        try{
            try(InputStream in=getContext().getAssets().open(name);FileOutputStream out=new FileOutputStream(tmp)){
                byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            }
            main(()->{
                Method load=app.getClass().getDeclaredMethod("load",Uri.class);load.setAccessible(true);
                load.invoke(app,Uri.fromFile(tmp));
                ((Spinner)field("who")).setSelection(people);
                ((Spinner)field("route")).setSelection(0);
            });
            mark("loaded "+name);
            main(()->{
                View v=(View)field("start");
                check(v.isEnabled()&&v.performClick()&&(Boolean)field("busy"),"start");
            });
            mark("inference "+name);boolean[] busy={true};
            long deadline=SystemClock.elapsedRealtime()+300000;
            do{
                SystemClock.sleep(250);
                main(()->busy[0]=(Boolean)field("busy"));
            }while(busy[0]&&SystemClock.elapsedRealtime()<deadline);
            check(!busy[0],"timeout");
            mark("check "+name);JSONObject[] doc={null};
            main(()->{
                doc[0]=(JSONObject)field("doc");
                check(doc[0]!=null,((TextView)field("status")).getText().toString());
                check(((ProgressBar)field("progress")).getProgress()==100,"progress");
                check(((LinearLayout)field("results")).getChildCount()>=3,"view");
                check((Boolean)field("ready"),"playback prepare");
            });
            JSONObject d=doc[0]; JSONArray turns=d.getJSONArray("turns");
            Set<Integer> who=new HashSet<>();int last=-1;
            for(int i=0;i<turns.length();i++){
                JSONObject t=turns.getJSONObject(i);int a=t.getInt("start"),b=t.getInt("end");
                check(a>=last && a>=0 && b>a && b<=d.getInt("durationMs"),"timestamp");
                last=a;if(t.getInt("speaker")>=0)who.add(t.getInt("speaker"));
            }
            emit("METRICS "+name+" route="+d.getString("route")+" ms="+d.getInt("durationMs")+
              " costMs="+d.getLong("elapsedMs")+" speakers="+who.size()+" turns="+turns.length()+
              " review="+d.getJSONArray("review").length()+" overlap="+d.getJSONArray("overlap").length()+
              " pssKiB="+Debug.getPss());
            check(d.getString("route").equals(mode),"route");
            check(who.size()==expected,"speaker count");
            check(!d.getString("raw").isEmpty(),"empty result");
            if(name.equals("mandarin.wav")){
                check(d.getString("raw").equals("开放时间早上九点至下午五点"),"mandarin reference");
                check(turns.length()==1&&turns.getJSONObject(0).getString("text").equals("开放时间早上九点至下午五点。"),"punctuation");
                main(()->{
                    MediaPlayer p=(MediaPlayer)field("player");p.setVolume(0,0);
                    LinearLayout view=(LinearLayout)field("results");
                    check(view.getChildAt(view.getChildCount()-1).performClick(),"tap transcript");
                });
                SystemClock.sleep(550);
                main(()->{
                    MediaPlayer p=(MediaPlayer)field("player");
                    check(p.isPlaying()&&p.getCurrentPosition()>300,"seek/play");p.pause();
                    LinearLayout options=(LinearLayout)((LinearLayout)field("results")).getChildAt(1);
                    options.getChildAt(0).performClick();check((Boolean)field("raw"),"raw view");
                    ((LinearLayout)((LinearLayout)field("results")).getChildAt(1)).getChildAt(0).performClick();
                    check(!(Boolean)field("raw"),"dialogue view");
                });
            }else if(name.equals("mono.mp3"))check(d.getString("raw").contains("时间早上"),"mp3 keyword");
            else if(name.equals("stereo.m4a")||name.equals("overlap.wav")){
                if(name.equals("overlap.wav")){
                    check(d.getJSONArray("overlap").length()>0,"simultaneous speech");
                    check(d.getJSONArray("review").length()>0,"overlap review");
                }
                check(d.getInt("channels")==2,"channels");
                for(int id=0;id<2;id++){
                    StringBuilder text=new StringBuilder();
                    for(int i=0;i<turns.length();i++)if(turns.getJSONObject(i).getInt("speaker")==id)
                       text.append(turns.getJSONObject(i).getString("text"));
                    check(text.toString().contains("时间早上"),"dual track "+id);
                }
            }
            emit("PASS "+name);passed++;
        }finally{tmp.delete();}
    }
    public void onStart(){
        guard();mark("runner-start");Bundle end=new Bundle();
        try{
            Intent intent=new Intent().setClassName("cn.tingxu.lab","cn.tingxu.lab.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mark("launch-request");
            intent.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            getTargetContext().startActivity(intent);
            mark("await-resume");
            check(resumed.await(20,java.util.concurrent.TimeUnit.SECONDS),"activity did not resume");
            main(()->check(field("start")!=null,"missing start button"));
            mark("ready");
            check(app!=null,"launch");
            String[] cases={"mandarin.wav","mono.mp3","stereo.m4a","group.wav","overlap.wav"};
            int[] people={1,1,2,0,2}, expected={1,1,2,4,2};
            for(int i=0;i<cases.length;i++){
                try{runCase(cases[i],people[i],expected[i],(i==2||i==4)?"separate":"mono");}
                catch(Throwable t){
                    emit("FAIL "+cases[i]+" "+stack(t));
                    boolean[] active={true};main(()->active[0]=(Boolean)field("busy"));if(active[0])break;
                }
            }
        }catch(Throwable t){emit("ABORT "+stack(t));}
        finally{
            end.putString("stream","\nTX SUMMARY "+passed+"/5\n");
            if(done.compareAndSet(false,true))finish(passed==5?Activity.RESULT_OK:Activity.RESULT_CANCELED,end);
        }
    }
}
