package cn.tingxu.lab.qa511
import android.app.*
import android.os.*
import android.content.Intent
import android.net.Uri
import android.view.*
import android.widget.*
import org.json.*
import java.io.*
import java.util.concurrent.*
import java.security.MessageDigest
import cn.tingxu.lab.*

// Test only. This APK is never embedded in the app. Isolated emulator, offline.
class Bench:Instrumentation(){
    private var task=""
    private val ctx get()=targetContext
    private val version get()=ctx.packageManager.getPackageInfo(ctx.packageName,0).longVersionCode.toInt()
    private val qa get()=File(ctx.cacheDir,"qa511").apply{mkdirs()}
    private val names=listOf("quote-mono","quote-stereo","quote-quiet","quote-pauses","accept-mono","accept-quiet","order-mono","order-stereo","order-quiet")
    override fun onCreate(args:Bundle?){super.onCreate(args);task=args?.getString("task").orEmpty();start()}
    fun log(s:String)=sendStatus(1,Bundle().apply{putString("stream","\nQA $version $s\n")})
    fun file(key:String):File {
        val f=File(qa,"$key.wav")
        context.assets.open("$key.wav").use{input->f.outputStream().use{input.copyTo(it)}}
        return f
    }
    fun runAsr(f:File,k:Int):JSONObject{
        check(f.isFile&&f.length()>0)
        val d=LocalEngine.run(ctx,Uri.fromFile(f),k,0){_,_->true}
        check(d.getInt("durationMs")>0&&d.getJSONArray("turns").length()>0)
        return d
    }
    fun signature(d:JSONObject):ByteArray{
        val bytes=d.getJSONArray("turns").toString().toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }
    fun quality(d:JSONObject,key:String):JSONObject{
        val a=d.getJSONArray("turns")
        val tokens=d.getJSONArray("tokens")
        val rev=d.getJSONArray("review")
        val voices=d.getJSONArray("speakers")
        val ids=(0 until a.length()).map{a.getJSONObject(it).getInt("speaker")}.filter{it>=0}.distinct()
        val counts=JSONArray()
        for(id in ids)counts.put((0 until tokens.length()).count{tokens.getJSONArray(it).getInt(1)==id})
        val gaps=JSONArray()
        for(i in 0 until voices.length()){
            val v=voices.getJSONArray(i)
            val l=v.getInt(0);val r=v.getInt(1)
            if(r-l>=400&&(0 until tokens.length()).none{tokens.getJSONArray(it).getInt(0) in (l-120)..(r+120)})
                gaps.put(JSONArray().put(l).put(r))
        }
        return JSONObject().put("key",key).put("costMs",d.getInt("elapsedMs"))
            .put("ms",d.getInt("durationMs")).put("channels",d.getInt("channels"))
            .put("modelReused",d.optBoolean("asrReused")).put("quietRecovered",d.optBoolean("quietLaneRecovered")).put("route",d.getString("route")).put("turns",a.length()).put("tokens",tokens.length())
            .put("speakers",ids.size).put("speakerTokens",counts)
            .put("uncertain",(0 until tokens.length()).count{tokens.getJSONArray(it).getInt(1)<0})
            .put("review",rev).put("overlap",d.getJSONArray("overlap")).put("emptySpeakerIntervals",gaps)
            .put("firstToken",tokens.getJSONArray(0).getInt(0))
            .put("lastToken",tokens.getJSONArray(tokens.length()-1).getInt(0))
    }
    fun synthetic(){
        val warm=runAsr(file("mandarin"),1)
        log("WARM ${warm.getInt("elapsedMs")}")
        val first=mutableMapOf<String,ByteArray>()
        for(round in 0..2)for(name in names){
            val d=runAsr(file(name),2)
            val hash=signature(d)
            if(round==0)first[name]=hash
            val o=quality(d,name).put("round",round+1).put("repeatSame",hash.contentEquals(first.getValue(name)))
            if(round==0){
                // Tokens are allowed solely for these bundled synthetic files.
                o.put("words",d.getJSONArray("tokens"))
                o.put("paragraphs",d.getJSONArray("turns"))
            }
            log("SYN $o")
        }
    }
    fun seed(){
        val c=Catalog(File(ctx.noBackupFilesDir,"transcripts"))
        val idx=LibraryIndex(ctx.noBackupFilesDir)
        try{
            check(c.snapshot().items.none{it.file.name=="项目复盘-长稿.wav"})
            val a=JSONArray()
            val n=600
            for(i in 0 until n){
                val line=when(i){
                    0->"我们先核对需求，下一项是试用安排。"
                    1->"请下周三把报价单发给我。"
                    5->"报价单的有效期为一个月。"
                    260->"现在谈预算。明天下午三点之前我会发送报价单。"
                    588->"请核对尾段定位，这里有第一个验收条件。"
                    592->"第二个验收条件是，周五之前确认所有交付物。"
                    597->"第二版验收清单仍在核对，尾段定位完成。"
                    599->"最后，请不要发送报价单，先等客户确认。"
                    else->"第"+(i+1)+"段，电话会议正在核对交付计划。小组已经汇报当前工作量，项目资料仍在整理中。"
                }
                a.put(JSONObject().put("start",i*6000).put("end",i*6000+5700).put("speaker",i%2).put("text",line))
            }
            val d=JSONObject().put("turns",a).put("tokens",JSONArray()).put("raw","").put("durationMs",3600000)
                .put("route","mono").put("review",JSONArray()).put("overlap",JSONArray())
            val id=c.saveSingle(AudioFile("content://qa.invalid/absent","项目复盘-长稿.wav",0,1700000000000),d.toString())
            idx.index(id,d)
            idx.saveCustomer(Customer("qa-a","合成客户甲",emptyList(),emptyList()),id)
            idx.saveCustomer(Customer("qa-b","合成客户乙",emptyList(),emptyList()))
            log("SEED 600 turns ${d.toString().toByteArray().size} bytes")
        }finally{idx.close()}
    }
    lateinit var activity:MainActivity
    val root get()=activity.window.decorView
    fun find(v:View,fn:(View)->Boolean):View?{
        if(v.visibility!=View.VISIBLE)return null
        if(fn(v))return v
        if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i),fn)?.let{return it}
        return null
    }
    fun label(t:String)=find(root){it is TextView&&it.text.toString().contains(t)}
    fun ancestor(v:View):View=if(v.isClickable)v else ancestor(v.parent as View)
    fun input()=find(root){it is EditText} as EditText
    fun waitUi(cond:()->Boolean){
        val start=SystemClock.elapsedRealtime()
        while(SystemClock.elapsedRealtime()-start<12000L){
            var ok=false
            runOnMainSync{ok=cond()}
            if(ok)return
            SystemClock.sleep(10)
        }
        error("UI condition timed out")
    }
    fun draw(action:()->Unit,ready:()->Boolean):Long{
        val latch=CountDownLatch(1)
        var elapsed=0L
        var begin=0L
        val l=ViewTreeObserver.OnDrawListener{
            if(latch.count==1L&&ready()){
                elapsed=SystemClock.elapsedRealtimeNanos()-begin
                latch.countDown()
            }
        }
        runOnMainSync{
            root.viewTreeObserver.addOnDrawListener(l)
            begin=SystemClock.elapsedRealtimeNanos()
            action()
        }
        check(latch.await(15,TimeUnit.SECONDS)){"draw timeout"}
        runOnMainSync{root.viewTreeObserver.removeOnDrawListener(l)}
        waitForIdleSync()
        return elapsed/1000
    }
    fun ui(){
        activity=startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        waitUi{label("项目复盘-长稿.wav")!=null}
        waitForIdleSync()
        fun back(){
            runOnMainSync{checkNotNull(find(root){it.contentDescription=="返回"}).performClick()}
            waitUi{label("项目复盘-长稿.wav")!=null&&find(root){it is EditText}!=null}
        }
        for(i in 0..12){
            runOnMainSync{val p=ctx.getSharedPreferences("queue",0);p.all.keys.filter{it.startsWith("pos")}.forEach{p.edit().remove(it).apply()}}
            val first=draw({ancestor(checkNotNull(label("项目复盘-长稿.wav"))).performClick()},{label("我们先核对需求")!=null})
            back()
            val query=draw({input().setText("尾段定位")},{label("请核对尾段定位")!=null})
            val late=draw({ancestor(checkNotNull(label("项目复盘-长稿.wav"))).performClick()},
                {find(root){it.contentDescription=="修订第 589 段"}!=null})
            val cards=arrayListOf<String>()
            runOnMainSync{
                find(root){if(it.contentDescription?.toString()?.startsWith("修订第 ")==true)cards.add(it.contentDescription.toString());false}
            }
            log("UI round=$i firstUs=$first searchUs=$query deepUs=$late cards=${cards.size}")
            back()
            draw({input().setText("")},{label("我们先核对需求")!=null})
        }
        runOnMainSync{activity.finish()}
    }
    fun retireCheck(){
        val f=file("mandarin")
        val a=runAsr(f,1)
        val b=runAsr(f,1)
        check(!a.optBoolean("asrReused"))
        check(b.optBoolean("asrReused"))
        check(signature(a).contentEquals(signature(b)))
        // The production timeout is eight seconds; query again after expiry.
        SystemClock.sleep(9200)
        val c=runAsr(f,1)
        check(!c.optBoolean("asrReused")&&signature(c).contentEquals(signature(b)))
        log("PASS model cold -> reused -> idle-expired; identical output")
    }

    override fun onStart(){
        val report=Bundle()
        try{
            check(Build.HARDWARE.startsWith("ranchu")||Build.HARDWARE.startsWith("goldfish"))
            check(android.provider.Settings.Global.getInt(ctx.contentResolver,"airplane_mode_on",0)==1)
            check(version in 510..511)
            when(task){
                "synthetic"->synthetic()
                "seed"->seed()
                "ui"->ui()
                "retire"->retireCheck()
                "cleanup"->{
                    check(qa.deleteRecursively())
                    check(!File(ctx.cacheDir,"qa511").exists())
                    log("CLEANED")
                }
                else->error("unknown test")
            }
            report.putString("stream","\nQA PASS $task\n");finish(Activity.RESULT_OK,report)
        }catch(e:Throwable){
            report.putString("stream","\nQA FAILED $task "+android.util.Log.getStackTraceString(e)+"\n")
            finish(Activity.RESULT_CANCELED,report)
        }
    }
}
