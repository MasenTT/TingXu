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
    public void onCreate(Bundle args){super.onCreate(args);mode=args==null?null:args.getString("fixture");start();}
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
        JSONObject original=OnPhone.engine(target,input,people);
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
            log("dual-mono "+turns.toString());
            require(raw.contains("雨伞带到车站")&&raw.contains("值班"),"ASR regression");
        }
        if(name.equals("mandarin.wav")||name.equals("mono.mp3"))
            require(raw.equals("开放时间早上九点至下午五点")&&turns.length()==1&&
                turns.getJSONObject(0).getString("text").equals(raw+"。"),"mandarin");
        log("PASS "+name+" turns="+turns.length()+" route="+route+" txt+json=ok costMs="+(SystemClock.elapsedRealtime()-begin));
    }
    private String mode;
    private Notification scanNote(NotificationManager nm){
        for(android.service.notification.StatusBarNotification n:nm.getActiveNotifications())
            if(n.getId()==4320&&"local_scan".equals(n.getNotification().getChannelId()))return n.getNotification();
        return null;
    }
    private void checkControls(Context ctx) throws Exception {
        Watch watch=Watch.Companion.get(ctx);
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        require(scanNote(nm)==null,"session already running");
        if("cleanup051".equals(mode)){
            Object owner=new Object();
            watch.attach(owner);
            try{
                for(int i=0;i<60 && watch.getState().getSnapshot().getFolders().size()!=3;i++)SystemClock.sleep(100);
                Map<Origin,Folder> dirs=watch.getState().getSnapshot().getFolders();
                require(dirs.size()==3,"three roots");
                for(Folder f:dirs.values())require(Uri.decode(f.getTree()).contains("primary:000-TingXu-Accept-051/"),"test roots");
                for(Origin o:dirs.keySet())watch.forget(o);
                for(int i=0;i<60 && !watch.getState().getSnapshot().getFolders().isEmpty();i++)SystemClock.sleep(100);
                require(watch.getState().getSnapshot().getFolders().isEmpty(),"unlink");
                require(ctx.getContentResolver().getPersistedUriPermissions().stream().noneMatch(x->android.provider.DocumentsContract.isTreeUri(x.getUri())),"grants");
                log("051 folders detached via Watch.forget; tree grants=0");
            }finally{watch.detach(owner);}
            return;
        }
        android.content.Intent service=new android.content.Intent(ctx,Listening.class);
        require(ctx.getSystemService(PowerManager.class).isInteractive()&&!ctx.getSystemService(KeyguardManager.class).isKeyguardLocked(),"visible only");
        log("READY launch MainActivity via adb within 10s");
        try{
            for(int i=0;i<100 && watch.getState().getSnapshot().getFolders().size()!=3;i++)SystemClock.sleep(100);
            require(watch.getState().getSnapshot().getFolders().size()==3,"sources");
            ctx.startForegroundService(service);
            for(int i=0;i<60 && (scanNote(nm)==null||watch.getUntil()==0);i++)SystemClock.sleep(100);
            Notification n=scanNote(nm);
            require(n!=null&&n.actions.length==1&&"停止扫描".contentEquals(n.actions[0].title)&&watch.getUntil()>0,"action");
            log("notification 4320 active; sending actual stop action");
            n.actions[0].actionIntent.send();
            for(int i=0;i<50 && (scanNote(nm)!=null||watch.getUntil()!=0);i++)SystemClock.sleep(100);
            require(scanNote(nm)==null&&watch.getUntil()==0,"stopped");
            log("STOP OK notification removed, session ended");
        }finally{ctx.stopService(service);}
    }
    private void fixture(){
        boolean ok=false;
        try{
            Context ctx=getTargetContext();
            android.content.ContentResolver resolver=ctx.getContentResolver();
            String base="primary:000-TingXu-Accept-051/";
            Set<String> expected=new HashSet<>(Arrays.asList("recorder","call_rec","app_rec"));
            Uri revoke=null;
            for(android.content.UriPermission p:resolver.getPersistedUriPermissions()){
                Uri uri=p.getUri();
                if(!android.provider.DocumentsContract.isTreeUri(uri))continue;
                require("com.android.externalstorage.documents".equals(uri.getAuthority()),"provider");
                String key=android.provider.DocumentsContract.getTreeDocumentId(uri);
                require(key.startsWith(base)&&expected.remove(key.substring(base.length()))&&p.isReadPermission(),"synthetic grants only");
                if(key.equals(base+"app_rec"))revoke=uri;
            }
            require(expected.isEmpty()&&revoke!=null,"require three separate 051 synthetic grants");
            require(ctx.checkSelfPermission("android.permission.READ_CONTACTS")!=0,"contacts permission must be off");
            if("stop051".equals(mode)||"cleanup051".equals(mode)){
                checkControls(ctx);
            }else if("revoke051".equals(mode)){
                resolver.releasePersistableUriPermission(revoke,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                require(resolver.getPersistedUriPermissions().stream().filter(x->android.provider.DocumentsContract.isTreeUri(x.getUri())&&x.isReadPermission()).count()==2,"grant count");
                log("ONLY SYNTHETIC app_rec REVOKED");
            }else{
                require("seed051".equals(mode)||"verify051".equals(mode),"unknown operation");
                LibraryIndex index=new LibraryIndex(ctx.getNoBackupFilesDir());
                Customer a=new Customer("510001-fixture","同名测试051",Arrays.asList("13900000511","13900000512"),Arrays.asList("Lin051"));
                Customer b=new Customer("510002-fixture","同名测试051",Arrays.asList("13900000513"),Collections.emptyList());
                List<Customer> pair=Arrays.asList(a,b);
                Map<String,Customer> existing=index.profiles();
                for(Customer c:pair){
                    if(existing.containsKey(c.getId()))require(c.equals(existing.get(c.getId())),"id conflict");
                    for(Customer old:existing.values())if(!c.getId().equals(old.getId()))
                        require(Collections.disjoint(c.getPhones(),old.getPhones())&&Collections.disjoint(c.getAliases(),old.getAliases()),"conflict");
                }
                if("seed051".equals(mode))for(Customer c:pair)if(!existing.containsKey(c.getId()))index.saveCustomer(c,null);
                Map<String,Customer> read=index.profiles();
                for(Customer c:pair)require(c.equals(read.get(c.getId())),"readback");
                log("READBACK 510001=同名测试051/13900000511/13900000512/Lin051 510002=同名测试051/13900000513");
                if("verify051".equals(mode)){
                    Map<String,Summary> links=index.summaries();
                    Map<String,String> wanted=new HashMap<>();
                    wanted.put("13900000511_20261215133000.wav",a.getId());
                    wanted.put("wechat_Lin051_20261215133300.wav",a.getId());
                    wanted.put("13900000513_20261215133400.wav",b.getId());
                    Catalog catalog=new Catalog(new File(ctx.getNoBackupFilesDir(),"transcripts"));
                    int found=0, unique=0;
                    Map<String,String> hits=index.search("周三下午来取");
                    for(Item t:catalog.snapshot().getItems()){
                        String name=t.getFile().getName();
                        if(name.equals("tx051-a-1797382533.wav")){
                            require(t.getStage()==Stage.DONE,"incomplete");unique++;
                        }
                        if(name.equals("wechat_Lin051_20261215133300.wav"))
                            require(hits.containsKey(t.getId()),"missing search hit");
                        if(!wanted.containsKey(name)||!t.getPresent()||t.getStandalone())continue;
                        require(t.getStage()==Stage.DONE&&wanted.get(name).equals(links.get(t.getId()).getUid()),"wrong link");
                        log("LINK "+name+" -> "+wanted.remove(name));found++;
                    }
                    require(found==3&&wanted.isEmpty(),"missing sample");
                    log("GROUPS 2+1 OK; SEARCH OK");
                    require(unique<=1,"duplicate completed sample");
                    if(unique==1)log("tx051-a-1797382533 count=1 DONE");
                }
            }
            ok=true;
        }catch(Throwable e){log("FAIL fixture "+e.getClass().getSimpleName()+" check isolated grants, contacts off, idle queue and fixture conflicts");}
        finish(ok?Activity.RESULT_OK:Activity.RESULT_CANCELED,new Bundle());
    }
    public void onStart(){
        if(mode!=null){fixture();return;}
        int passed=0;
        String[] names={"mandarin.wav","mono.mp3","stereo.m4a","overlap.wav","group.wav","dual-mono.wav","stereo-known.wav"};
        int[] people={1,1,2,2,0,2,2},counts={1,1,2,2,4,2,2};
        try{
            target=getTargetContext();
            log("STEP headless-init");
            dir=Files.createTempDirectory(target.getCacheDir().toPath(),"check-").toFile();


            for(int i=0;i<names.length;i++){
                try{runCase(names[i],people[i],i==2||i==3||i==6?"separate":"mono",counts[i]);passed++;}
                catch(Throwable t){log("FAIL "+names[i]+" "+android.util.Log.getStackTraceString(t));}
            }
            if(passed==names.length){
                log("CORE 7/7");
                CatalogTest.run(new File(dir,"queue-check"));log("PASS queue");passed++;
                OnPhone.checkEditor(dir);log("PASS editor+srt");passed++;
                OnPhone.checkIndex(dir);log("CUSTOMERS OK");log("PASS archive+search");passed++;
            }
        }catch(Throwable t){log("ABORT "+android.util.Log.getStackTraceString(t));}
        finally{
            clean(dir);
            Bundle b=new Bundle();b.putString("stream","\nTX SUMMARY "+passed+"/"+(names.length+3)+"\n");
            finish(passed==names.length+3?Activity.RESULT_OK:Activity.RESULT_CANCELED,b);
        }
    }
}
