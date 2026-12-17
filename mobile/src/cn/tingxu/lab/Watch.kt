package cn.tingxu.lab

import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.database.ContentObserver
import android.os.CancellationSignal
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.OpenableColumns
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Col
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CancellationException

object LocalEngine {
    // The ASR weights are big. Only keep them across a short burst of jobs
    // on non-low-RAM devices; the recognizer slot never contains a stream.
    private val retire=java.util.concurrent.ScheduledThreadPoolExecutor(1){r->
        Thread(r,"TingXu-model-retire").apply{isDaemon=true}
    }.apply{removeOnCancelPolicy=true}
    private var idle:java.util.concurrent.ScheduledFuture<*>?=null
    @Volatile private var loaded=false
    private fun dispose(){if(loaded)Native{_,_->false}.releaseIdleModel()}
    fun trim(){if(loaded)retire.execute{dispose()}}
    private fun retireModel(ctx:Context){
        val keep=runCatching{
            val manager=ctx.getSystemService(android.app.ActivityManager::class.java)
            val m=android.app.ActivityManager.MemoryInfo()
            manager.getMemoryInfo(m)
            !manager.isLowRamDevice && !m.lowMemory && m.availMem>m.threshold+420L*1024*1024
        }.getOrDefault(false)
        if(keep)idle=retire.schedule({dispose()},8,TimeUnit.SECONDS)
        else dispose()
    }
    // A manual import and a queued task must never load competing native models.
    @Synchronized fun run(ctx:Context,source:Uri,people:Int,mode:Int,clip:IntRange?=null,
                          report:(Int,String)->Boolean):JSONObject {
        fun checkProgress(p:Int,label:String){if(!report(p,label))throw CancellationException("已停止")}
        checkProgress(0,"准备本机模型")
        val begin=System.nanoTime()
        val dir=File(ctx.cacheDir,"run-"+begin)
        check(dir.mkdirs()){"无法准备临时空间"}
        try {
            val models=File(ctx.noBackupFilesDir,"models-"+ctx.packageManager.getPackageInfo(ctx.packageName,0).lastUpdateTime)
            ctx.noBackupFilesDir.listFiles()?.filter{it.name.startsWith("models-") && it!=models}?.forEach{it.deleteRecursively()}
            models.mkdirs()
            for(name in ctx.assets.list("models")!!.sorted()){
                val dst=File(models,name)
                if(!dst.isFile){
                    val tmp=File(models,"$name.part")
                    ctx.assets.open("models/$name").use{input->tmp.outputStream().use{input.copyTo(it,131072)}}
                    check(tmp.renameTo(dst)){"模型写入失败，请检查可用空间"}
                }
                checkProgress(0,"准备本机模型")
            }
            // Optional, user-initiated local correction only. Decode the source
            // once; do not multiply the work of normal or background jobs.
            val variants=if(clip!=null&&clip.last-clip.first<30_000)listOf(14_080,17_600) else emptyList()
            var pass=0
            val native=Native{p,label->
                if(variants.isEmpty())report(p,label)
                else report((100*pass+p)/(1+variants.size),"第 "+(pass+1)+" 遍 · "+label)
            }
            val pcm=File(dir,"audio.pcm")
            checkProgress(0,"读取录音并转换为 16 kHz")
            val ch=Decode.unpack(ctx,source,File(dir,"decode.src"),pcm,native)
            checkProgress(0,"准备识别")
            if(ch==1&&mode==1)error("此文件为单声道，请选自动判断")
            val actualMode=if(mode==0&&people!=0&&people!=2)2 else mode
            val audio=if(clip==null)pcm else {
                val cut=File(dir,"part.pcm")
                java.io.RandomAccessFile(pcm,"r").use{f->
                    val from=clip.first.coerceAtLeast(0)*32L*ch
                    val bytes=minOf(f.length(),(clip.last+1L)*32L*ch)-from
                    require(bytes in 1..(32L*ch*120000)){"请选择两分钟以内的片段"}
                    f.seek(from)
                    val buf=ByteArray(bytes.toInt());f.readFully(buf);cut.writeBytes(buf)
                }
                cut
            }
            loaded=true
            idle?.cancel(false)
            val result=try {
                fun decode(f:File)=JSONObject(String(native.analyze(models.path,f.path,ch,people,actualMode),Charsets.UTF_8))
                val best=decode(audio)
                if(variants.isNotEmpty()){
                    val more=org.json.JSONArray()
                    for(rate in variants){
                        pass++
                        checkProgress(100*pass/(1+variants.size),"复核语速变化")
                        val sample=File(dir,"review-$rate.pcm")
                        try{
                            native.convert(audio.path,sample.path,rate,ch)
                            // Variant timings are never adopted: only a user-confirmed
                            // string can replace this turn, preserving its time range.
                            more.put(decode(sample).put("inputRate",rate))
                        }catch(e:CancellationException){throw e}
                        catch(e:java.io.IOException){
                            // Keep the original proposal on a temporary-space failure.
                            checkProgress(100*pass/(1+variants.size),"保留已完成的候选")
                            break
                        }finally{sample.delete()}
                    }
                    best.put("localProposals",more)
                }
                best
            }finally{
                retireModel(ctx)
            }
            return result.put("elapsedMs",(System.nanoTime()-begin)/1000000)
        }finally{dir.deleteRecursively()}
    }
}
object Trees {
    // A folder can be a directory under a shared SAF grant. Never widen the grant.
    fun root(u:Uri)=Docs.buildTreeDocumentUri(requireNotNull(u.authority),Docs.getTreeDocumentId(u))
    fun id(u:Uri)=if(u.pathSegments.size==4)Docs.getDocumentId(u) else Docs.getTreeDocumentId(u)
    fun target(u:Uri,o:Origin):Uri {
        val base=Docs.getTreeDocumentId(u)
        val path=base.substringAfter(':')
        val leaf=path.substringAfterLast('/')
        val tail=when {
            u.authority!="com.android.externalstorage.documents"->""
            leaf=="MIUI"->o.folder.substringAfter('/')
            leaf=="sound_recorder"&&o!=Origin.RECORDER->o.folder.substringAfterLast('/')
            else->""
        }
        require(leaf!="call_rec"||o==Origin.PHONE){"call_rec 是电话目录，请改选电话录音"}
        require(leaf!="app_rec"||o==Origin.WECHAT){"app_rec 是微信共用目录，请改选微信通话"}
        return if(tail.isEmpty())u else Docs.buildDocumentUriUsingTree(u,"$base/$tail")
    }
    fun same(a:Uri,b:Uri)=a.authority==b.authority&&id(a)==id(b)

    private val fields=arrayOf(Col.COLUMN_DOCUMENT_ID,Col.COLUMN_DISPLAY_NAME,Col.COLUMN_SIZE,
        Col.COLUMN_LAST_MODIFIED,Col.COLUMN_MIME_TYPE,Col.COLUMN_FLAGS)
    // The recorder root also contains the call_rec and app_rec subdirectories.
    // Only list direct children, so authorizing one source does not enable another.
    fun children(tree:Uri)=Docs.buildChildDocumentsUriUsingTree(tree,id(tree))
    fun list(ctx:Context,tree:Uri,cancel:CancellationSignal?=null):FolderScan{
        if(tree.pathSegments.size==4){
            ctx.contentResolver.query(tree,arrayOf(Col.COLUMN_MIME_TYPE),null,null,null,cancel).use{c->
                require(c!=null&&c.moveToFirst()&&c.getString(0)==Col.MIME_TYPE_DIR){"子目录不存在，请先生成一段录音再接入"}
            }
        }
        val children=children(tree)
        return requireNotNull(ctx.contentResolver.query(children,fields,null,null,null,cancel)){"目录暂不可用"}.use{c->
            val files=ArrayList<AudioFile>()
            var otherFiles=0
            var subfolders=0
            while(c.moveToNext()){
                cancel?.throwIfCanceled()
                val mime=c.getString(4).orEmpty()
                val name=c.getString(1)?:continue
                if(name.startsWith("."))continue
                if(mime==Col.MIME_TYPE_DIR){
                    if(name !in setOf("call_rec","app_rec"))subfolders++
                    continue
                }
                if(!AudioFile.supported(name,mime)){otherFiles++;continue}
                val u=Docs.buildDocumentUriUsingTree(tree,c.getString(0))
                files.add(AudioFile(u.toString(),name,if(c.isNull(2))-1 else c.getLong(2),c.getLong(3),
                    c.getInt(5) and Col.FLAG_PARTIAL != 0))
            }
            check(!c.extras.getBoolean(Docs.EXTRA_LOADING)&&c.extras.getString(Docs.EXTRA_ERROR)==null){"目录尚未加载完成"}
            FolderScan(files,otherFiles,subfolders)
        }
    }
    fun matches(ctx:Context,f:AudioFile):Boolean =
        ctx.contentResolver.query(Uri.parse(f.uri),fields,null,null,null)?.use{c->
            c.moveToFirst()&&!c.isNull(2)&&c.getLong(2)==f.size&&c.getLong(3)==f.modified&&
                c.getInt(5) and Col.FLAG_PARTIAL == 0
        }==true
}

data class WatchState(val snapshot:Snapshot,val errors:Map<Origin,String>,val message:String,val scanTime:Long,val times:Map<Origin,Long> = emptyMap(),val checking:Origin?=null,val sourceDetails:Map<Origin,String> = emptyMap())
class Watch private constructor(private val ctx:Context) {
    companion object {
        private var holder:Watch?=null
        @Synchronized fun get(ctx:Context)=holder?:Watch(ctx.applicationContext).also{holder=it}
    }
    private val serial=Executors.newSingleThreadScheduledExecutor()
    private val documents=SavedDocumentLane(serial,Executors.newSingleThreadExecutor())
    private val scanLane=DirectoryReadLane(Executors.newSingleThreadExecutor(),serial)
    private val providerReads=BoundedProviderReads<Origin>(Executors.newFixedThreadPool(Origin.values().size))
    private var directoryObserver:ContentObserver?=null
    private var hintTimer:java.util.concurrent.ScheduledFuture<*>?=null
    private var pendingHint:ScanKick?=null
    private var sessionTag:String?=null
    private var cycleCount=0L
    private var pulsePrevious:ExecutionClock?=null
    private var pulseRecorded=0L
    private var folderGeneration=0L
    private var returnScanPending=false
    private var reopenScanPending=false
    private val executionRevision=java.util.concurrent.atomic.AtomicLong(0)
    private val refreshReplies=mutableListOf<(Boolean,String)->Unit>()
    private val asr=Executors.newSingleThreadExecutor()
    private val importer=Executors.newSingleThreadExecutor()
    private val shares by lazy {SharedRecordings(File(ctx.noBackupFilesDir,"shared-recordings-v1"))}
    private val microphone by lazy {SharedRecordings(File(ctx.noBackupFilesDir,"mic-recordings-v1"),prefix=SharedRecordings.MIC_PREFIX)}
    private fun audioStore(uri:String)=if(uri.startsWith(SharedRecordings.MIC_PREFIX))microphone else shares
    private val catalog by lazy {Catalog(File(ctx.noBackupFilesDir,"transcripts"))}
    private val errors=mutableMapOf<Origin,String>()
    private var lastScan=0L
    private var scanStartedElapsed:Long?=null
    private var awaitingStability=false
    private val discovered=LinkedHashMap<String,TimedPoint>()
    private fun rememberDiscovery(id:String,time:TimedPoint){
        discovered[id]=time
        if(discovered.size>256)discovered.remove(discovered.keys.first())
    }
    @Volatile var state=WatchState(Snapshot(emptyMap(),emptyList()),emptyMap(),"",0L)
        private set
    @Volatile var progress=""
        private set
    @Volatile private var foreground:Any?=null
    @Volatile private var cancelId:String?=null
    private var current:String?=null
    private var currentManual=false
    private val prefs=ctx.getSharedPreferences("queue",Context.MODE_PRIVATE)
    @Volatile var paused=prefs.getBoolean("paused",false)
        private set
    @Volatile var chargeOnly=prefs.getBoolean("chargeOnly",false)
        private set
    internal val plan=ScanPlanRuntime.get(ctx)
    val lostPlan get()=plan.state.lostAt
    @Volatile private var backgroundToken:Any?=null
    private var completion:(()->Unit)?=null
    private var expires=0L
    @Volatile private var interrupted:String?=null
    val diary=ScanDiary(ctx)
    private val sourceDetails=mutableMapOf<Origin,String>()
    private val times=mutableMapOf<Origin,Long>()
    @Volatile var checking:Origin?=null
        private set
    @Volatile var until=0L
        private set
    @Volatile private var session:Any?=null
    private val screenObserver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){
            executionRevision.incrementAndGet()
            if(session!=null)submit{requestHint(ScanKick.SCREEN)}
        }
    }
    // Passive, process-local observation only. It never starts the app.
    private val screenObserved=runCatching{
        val filter=IntentFilter().apply{
            addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT)
        }
        if(android.os.Build.VERSION.SDK_INT>=33)ctx.registerReceiver(screenObserver,filter,Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") ctx.registerReceiver(screenObserver,filter)
        true
    }.getOrDefault(false)
    private fun userFront(dark:Boolean=screenOff())=foreground!=null&&!dark
    private fun active()=session!=null||backgroundToken!=null||userFront()
    private fun clearObservers(){
        directoryObserver?.let{runCatching{ctx.contentResolver.unregisterContentObserver(it)}}
        directoryObserver=null
    }
    private fun bindObservers(){
        clearObservers()
        if(session==null)return
        val observer=object:ContentObserver(null){
            override fun onChange(selfChange:Boolean){submit{
                if(directoryObserver===this&&session!=null)requestHint(ScanKick.PROVIDER)
            }}
        }
        directoryObserver=observer
        var count=0
        for(f in catalog.snapshot().folders.values.filter{it.enabled}){
            if(runCatching{
                val tree=Uri.parse(f.tree)
                check(canRead(tree))
                // The selected folder's children only, not the storage root.
                ctx.contentResolver.registerContentObserver(Trees.children(tree),false,observer)
            }.isSuccess)count++
        }
        android.util.Log.i("TXPipeline","会话="+sessionTag+" 注册目录变更通知 "+count+"；不支持通知时继续低频检查")
    }
    private fun requestHint(kick:ScanKick){
        if(session==null)return
        if(pendingHint==null||kick==ScanKick.SCREEN)pendingHint=kick
        if(hintTimer!=null||scanLane.running)return
        val delay=notificationScanDelay(android.os.SystemClock.elapsedRealtime(),scanStartedElapsed)
        hintTimer=serial.schedule({
            hintTimer=null
            val next=pendingHint
            if(session!=null&&next!=null&&!scanLane.running){
                pendingHint=null
                safely{scan(kick=next)}
            }
        },delay,TimeUnit.MILLISECONDS)
    }
    private fun pulse(){
        if(session==null)return
        val now=ExecutionClock(android.os.SystemClock.elapsedRealtime(),android.os.SystemClock.uptimeMillis())
        val prior=pulsePrevious
        pulsePrevious=now
        val gap=prior?.let{cpuSleepGap(it,now)}?:0
        if(gap>=3000||pulseRecorded==0L||now.elapsed-pulseRecorded>=30000){
            pulseRecorded=now.elapsed
            val idle=ctx.getSystemService(android.os.PowerManager::class.java).isDeviceIdleMode
            val lag=prior?.let{now.elapsed-it.elapsed}?:0
            diary.notePulse("会话="+sessionTag+" 心跳@"+System.currentTimeMillis()+" "+executionPoint().trace+
                " · 系统深度空闲="+idle+" · 距上次 "+lag+"ms · CPU挂起估计 "+gap+"ms · 查询执行中="+scanLane.running)
        }
    }
    fun listen(owner:Any,end:Long,tag:String)=submit{
        session=owner;sessionTag=tag;until=end;executionRevision.incrementAndGet()
        pulsePrevious=null;pulseRecorded=0L
        bindObservers();pulse()
        diary.log("持续扫描已开启")
        scan(kick=ScanKick.SESSION)
    }
    fun failedSession()=submit{
        diary.log("持续扫描启动失败");publish("无法启动，请检查通知与后台限制")
    }
    fun unlisten(owner:Any,reason:String)=submit{
        if(session===owner){
            session=null;sessionTag=null;until=0L;executionRevision.incrementAndGet()
            clearObservers();hintTimer?.cancel(false);hintTimer=null;pendingHint=null
            diary.log(reason)
            if(!active())interrupted=current
            publish(reason)
        }
    }
    private fun executionMode(dark:Boolean=screenOff())=when{
        userFront(dark)->ExecutionMode.FRONT
        session!=null->ExecutionMode.CONTINUOUS
        backgroundToken!=null->ExecutionMode.PERIODIC
        else->ExecutionMode.INACTIVE
    }
    private fun mode()=executionMode().title
    private fun executionPoint():ExecutionPoint{
        val revision=executionRevision.get()
        val dark=screenOff()
        val m=executionMode(dark)
        val locked=ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        return ExecutionPoint(m,dark,locked,revision,screenObserved&&revision==executionRevision.get())
    }
    private fun screenOff()=!ctx.getSystemService(android.os.PowerManager::class.java).isInteractive
    private fun trace()=mode()+if(screenOff())"息屏" else "亮屏"
    private fun refreshPlan(trigger:PlanTrigger):Boolean{
        val before=plan.state
        val enabled=catalog.snapshot().folders.values.any{it.enabled}
        val after=plan.reconcile(trigger,enabled)
        return enabled&&(after.outage||after.lostAt!=before.lostAt||after.restoredAt!=before.restoredAt)
    }
    fun repairPlan()=submit{
        val recovering=refreshPlan(PlanTrigger.MANUAL)
        val message=when(plan.state.status){
            PlanStatus.REGISTERED->if(recovering)"计划已重新登记，将在前台补扫。锁屏执行仍由系统安排。" else "定期计划已登记"
            PlanStatus.OFF->"请先接入并开启录音来源"
            PlanStatus.MISSING,PlanStatus.NOT_REGISTERED->"系统尚未登记。保持听叙打开可以处理新增录音。"
            PlanStatus.UNKNOWN->"读取系统计划失败。仍可在前台扫描，本机录音不受影响。"
        }
        publish(message)
        if(userFront())scan(returned=true,reopened=recovering,kick=ScanKick.MANUAL)
    }
    private fun charging()=ctx.getSystemService(android.os.BatteryManager::class.java).isCharging
    fun historyWait()=historyWaitReason(paused,chargeOnly,charging())
    fun pauseBatch(value:Boolean)=submit{
        paused=value;prefs.edit().putBoolean("paused",value).apply()
        if(value&&currentManual)interrupted=current
        publish(if(value)"已暂停补转" else "已恢复补转")
    }
    fun onlyCharging(value:Boolean)=submit{
        chargeOnly=value;prefs.edit().putBoolean("chargeOnly",value).apply()
        if(value&&currentManual&&!charging())interrupted=current
        publish("补转设置已保存")
    }
    fun cancelBatch()=submit{
        catalog.cancelBatch()
        if(currentManual)cancelId=current
        publish("已取消补转，保留原录音")
    }
    private fun schedule(){refreshPlan(PlanTrigger.CONFIG);if(session!=null)bindObservers()}
    fun background(token:Any,done:()->Unit)=submit{
        val before=executionMode()
        backgroundToken=token;completion=done
        if(before!=executionMode())executionRevision.incrementAndGet()
        diary.mark("periodicDispatch",System.currentTimeMillis());diary.log("系统已派发定期扫描")
        expires=android.os.SystemClock.elapsedRealtime()+8*60000
        try{scan(kick=ScanKick.PERIODIC)}catch(e:Exception){finishBackground();throw e}
    }
    private fun finishBackground(){
        val callback=completion
        val before=executionMode()
        completion=null;backgroundToken=null
        if(before!=executionMode())executionRevision.incrementAndGet()
        callback?.invoke()
    }
    fun stopBackground(token:Any)=submit{
        if(token===backgroundToken){
            if(!userFront()&&session==null)interrupted=current
            val before=executionMode()
            completion=null;backgroundToken=null
            if(before!=executionMode())executionRevision.incrementAndGet()
        }
    }
    private fun publish(message:String=""){
        state=WatchState(catalog.snapshot(),errors.toMap(),message,lastScan,times.toMap(),checking,sourceDetails.toMap())
    }
    private fun safely(action:()->Unit){
        try{action()}catch(e:Exception){
            state=state.copy(message=when(e){
                is SecurityException->"未取得目录读取权限，请重新授权"
                is IllegalArgumentException->e.message?:"请重新选择目录"
                is IllegalStateException->e.message?:"任务状态异常"
                else->"本地读写异常，请检查可用空间或目录权限"
            })
        }
    }
    private fun submit(action:()->Unit){serial.execute{safely(action)}}
    init {
        submit{diary.recover()}
        serial.scheduleWithFixedDelay({if(active())safely{
            expireBackground()
            if(!active())return@safely
            kickShared();pulse()
            val elapsed=android.os.SystemClock.elapsedRealtime()
            val previous=scanStartedElapsed
            if(!scanLane.running&&(previous==null||elapsed-previous>=automaticScanSpacing(executionMode(),screenOff(),awaitingStability)))scan(kick=ScanKick.TIMER)
        }},6,6,TimeUnit.SECONDS)
    }
    private var firstOpen=true
    private fun audit(t:Item,event:String,point:ExecutionPoint=executionPoint()){
        val token=evidenceToken(t.file.name,t.id)
        diary.log("样本=$token $event "+point.trace)
    }
    fun attach(owner:Any){
        foreground=owner;executionRevision.incrementAndGet()
        submit{
            val reopened=firstOpen
            diary.log((if(reopened)"进程首次打开" else "返回前台")+" "+trace())
            if(reopened){
                // The persisted result and task ID are distinct from proof of
                // completion while locked. Reconcile once; do not transcribe again.
                catalog.acceptShared(shares.inventory()+microphone.inventory(),reconcile=true)
                if(catalog.restoredResults>0){
                    diary.mark("restoredResult",System.currentTimeMillis())
                    diary.log("恢复已保存稿件 "+catalog.restoredResults+" 条 · 未重新转写")
                }
                firstOpen=false
                publish()
            }
            kickShared()
            val recovering=refreshPlan(PlanTrigger.FOREGROUND)
            scan(returned=true,reopened=reopened||recovering,kick=ScanKick.RETURN);loadDirectory();publish()
        }
    }
    fun detach(owner:Any){
        if(foreground===owner){foreground=null;executionRevision.incrementAndGet()}
    }
    fun refresh(reply:(Boolean,String)->Unit)=submit{
        refreshReplies.add(reply)
        try{scan(kick=ScanKick.MANUAL)}catch(e:Exception){
            reportRefresh(false,"扫描未完成。请检查录音目录权限或稍后重试。");throw e
        }
    }
    private fun reportRefresh(needsSource:Boolean,message:String){
        val pending=refreshReplies.toList()
        refreshReplies.clear()
        pending.forEach{it(needsSource,message)}
    }
    fun choose(origins:List<Origin>,grant:Uri,report:(String)->Unit)=submit{
        checking=origins.first();publish()
        val summary=mutableListOf<String>()
        try{
            ctx.contentResolver.takePersistableUriPermission(grant,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            require(ctx.contentResolver.persistedUriPermissions.any{it.isReadPermission&&it.uri==grant}){"未保留授权，请从系统文件选择器重试"}
            for(o in origins){
                val outcome=try{
                    val tree=Trees.target(grant,o)
                    val name=Trees.id(tree).substringAfter(':')
                    val detail=connect(o,tree)
                    "$name\n已接入 · $detail"
                }catch(e:Exception){
                    when(e){
                        is IllegalArgumentException->e.message?:"请重新选择"
                        is SecurityException->"目录不可读，请改选对应子目录"
                        else->"无法读取，请确认已生成录音并直接选择该目录"
                    }
                }
                summary.add(o.title+" · "+outcome)
            }
        }catch(e:Exception){summary.add("未能保留读取授权，请手动浏览并选择本机文件夹。")}
        finally{
            release(grant)
            checking=null;publish()
            report(summary.joinToString("\n\n"))
        }
    }
    private fun connect(o:Origin,tree:Uri):String{
        val old=catalog.snapshot().folders[o]
        require(catalog.snapshot().folders.none{it.key!=o&&Trees.same(Uri.parse(it.value.tree),tree)}){"同一目录不能绑定两个来源"}
        require(catalog.snapshot().items.none{it.origin==o&&it.stage==Stage.RUNNING}){"请先等待该来源完成转写"}
        val signal=CancellationSignal()
        val result=providerReads.read(o,70_000L,onTimeout={signal.cancel()}){Trees.list(ctx,tree,signal)}
        // Reject an in-flight scan of the old grant or baseline, even if the
        // user disables and re-enables the exact same folder before it finishes.
        folderGeneration++
        val files=result.files
        val name=Trees.id(tree).substringAfterLast('/').substringAfterLast(':')
        if(old?.tree!=tree.toString()||!old.enabled){
            val seen=catalog.snapshot().items.map{it.id}.toHashSet()
            val folder=Folder(tree.toString(),name,true,true)
            if(old!=null&&old.tree!=folder.tree&&Trees.same(Uri.parse(old.tree),tree)){
                catalog.rebase(o,folder){value->
                    val file=Uri.parse(value)
                    if(Trees.root(file)==Trees.root(Uri.parse(old.tree)))
                        Docs.buildDocumentUriUsingTree(tree,Docs.getDocumentId(file)).toString()
                    else value
                }
            }else catalog.configure(o,folder)
            catalog.observe(o,files,System.currentTimeMillis())
            index.discovered(catalog.snapshot().items.filter{it.id !in seen},System.currentTimeMillis())
        }else catalog.observe(o,files,System.currentTimeMillis())
        if(old!=null&&old.tree!=tree.toString())release(Uri.parse(old.tree))
        times[o]=System.currentTimeMillis()
        schedule();errors.remove(o);diary.log(o.title+"已接入")
        return result.description().also{sourceDetails[o]=it}
    }
    private fun release(tree:Uri){
        val grant=Trees.root(tree)
        if(catalog.snapshot().folders.values.none{Trees.root(Uri.parse(it.tree))==grant})
            runCatching{ctx.contentResolver.releasePersistableUriPermission(grant,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
    }
    fun enable(o:Origin,on:Boolean)=submit{
        val f=catalog.snapshot().folders[o]?:return@submit
        catalog.configure(o,f.copy(enabled=on));folderGeneration++
        schedule();errors.remove(o);if(on)scan()else publish("已关闭，待处理文件转入历史")
    }
    fun forget(o:Origin)=submit{
        val f=catalog.snapshot().folders[o]?:return@submit
        catalog.configure(o,null);folderGeneration++;times.remove(o);sourceDetails.remove(o);diary.log(o.title+"已解除");schedule();release(Uri.parse(f.tree));errors.remove(o);publish("已解除目录授权，保留本机转写稿")
    }
    fun request(ids:Set<String>)=submit{
        catalog.request(ids,System.currentTimeMillis())
        val isShared=catalog.snapshot().items.any{it.id in ids&&it.shared}
        if(isShared)kickShared()
        publish(if(isShared)"已放入转写队列" else "已选入队，等待文件稳定")
    }
    fun audioUri(item:Item):Uri? {
        if(!item.present)return null
        return if(item.shared)audioStore(item.file.uri).local(item.file.uri)?.let{Uri.fromFile(it)} else Uri.parse(item.file.uri)
    }
    // A confirmed send imports exactly this URI, not its parent or any other recording.
    fun receiveShare(uri:Uri,copied:()->Unit,reply:(Boolean,String)->Unit){
        val confirmed=android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("TXShare","确认导入")
        importer.execute{
            val saved=try{
                if(uri.scheme!="content"||uri.authority.isNullOrBlank())throw ShareProblem("请在录音机中选择一条录音再分享")
                if(ctx.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    !=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    throw ShareProblem("录音机未授予读取权限，请重新分享")
                val resolver=ctx.contentResolver
                val metadata=runCatching{
                    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use{c->
                        if(c.moveToFirst())(if(c.isNull(0))null else c.getString(0)) to (if(c.isNull(1))null else c.getLong(1)) else null
                    }
                }.getOrNull()
                shares.receive(metadata?.first,metadata?.second,System.currentTimeMillis(),
                    open={resolver.openInputStream(uri)?:throw ShareProblem("录音机没有提供音频，请重新分享")},
                    valid={file->
                        val media=MediaExtractor()
                        try{
                            media.setDataSource(file.absolutePath)
                            val track=(0 until media.trackCount).asSequence().map{media.getTrackFormat(it)}
                                .firstOrNull{it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
                                ?:throw ShareProblem("所分享的文件没有可用录音")
                            if(track.containsKey(MediaFormat.KEY_DURATION)&&track.getLong(MediaFormat.KEY_DURATION)>3600000000L)
                                throw ShareProblem("单条录音最长 60 分钟")
                        }catch(e:ShareProblem){throw e}
                        catch(_:Exception){throw ShareProblem("听叙无法打开该音频格式，未导入")}
                        finally{media.release()}
                    })
            }catch(e:Exception){
                reply(false,when(e){
                    is ShareProblem->e.message?:"未导入"
                    is SecurityException->"录音读取权限已失效，请重新分享"
                    else->"无法保存录音，请检查存储空间后重新分享"
                })
                return@execute
            }
            val id=SharedRecordings.id(saved.uri)
            val copiedAt=android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("TXShare","副本落盘 "+id.take(8)+" 复制耗时="+(copiedAt-confirmed)+"ms")
            copied()
            submit{
                val repeated=try {
                    val receipt=shares.committed(saved.uri)?:throw ShareProblem("本机副本已移除，请重新分享")
                    val wasPresent=state.snapshot.items.any{it.id==id&&it.present}
                    catalog.acceptShared(listOf(receipt))
                    publish()
                    wasPresent
                }catch(e:Exception){
                    reply(false,if(e is ShareProblem)e.message?:"未导入" else "副本已保存，重开听叙可继续处理")
                    return@submit
                }
                val queuedAt=android.os.SystemClock.elapsedRealtime()
                android.util.Log.i("TXShare",(if(repeated)"复用已有任务 " else "写入队列 ")+id.take(8)+" 落盘至入队="+(queuedAt-copiedAt)+"ms")
                reply(true,if(repeated)"这条录音已导入，可在任务或录音页查看" else "已保存本机副本，转写进度在任务页")
                kickShared();publish()
            }
        }
    }
    internal fun receiveMic(file:File,reply:(Boolean,String)->Unit){
        importer.execute{
            val saved=try{
                microphone.receive("现场录音 "+java.text.SimpleDateFormat("MM-dd HH-mm-ss",java.util.Locale.CHINA).format(java.util.Date())+".m4a",
                    file.length(),System.currentTimeMillis(),{file.inputStream()},{valid->
                        val reader=android.media.MediaExtractor()
                        try{
                            reader.setDataSource(valid.path)
                            check((0 until reader.trackCount).any{
                                reader.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/")==true
                            })
                        }finally{reader.release()}
                    })
            }catch(_:Exception){
                reply(false,"录音未保存，请检查存储空间后重新录制")
                return@execute
            }finally{file.delete()}
            submit{
                try{catalog.acceptShared(listOf(saved));publish()}
                catch(_:Exception){
                    reply(false,"录音已保存在本机，重新打开听叙即可恢复任务")
                    return@submit
                }
                reply(true,"录音已保存，已加入本机转写")
                kickShared();publish()
            }
        }
    }
    private fun kickShared(){
        if(userFront()&&current==null)catalog.claim(emptySet(),allowShared=true)?.let{start(it)}
    }
    fun cancel(id:String)=submit{
        if(current==id)cancelId=id else catalog.finish(id,null,cancel=true)
        publish("已请求取消")
    }
    private val index by lazy {LibraryIndex(ctx.noBackupFilesDir)}
    @Volatile var summaries:Map<String,Summary> = emptyMap()
        private set
    @Volatile var customers:Map<String,Customer> = emptyMap()
        private set
    @Volatile var directory:List<PhoneEntry> = emptyList()
        private set

    val contactsOn get()=prefs.getBoolean("matchContacts",false)&&Directory.granted(ctx)
    private fun loadDirectory(){
        if(!Directory.granted(ctx))prefs.edit().putBoolean("matchContacts",false).apply()
        directory=if(contactsOn)runCatching{Directory.read(ctx)}.getOrElse{emptyList()} else emptyList()
    }
    fun contacts(on:Boolean)=submit{
        prefs.edit().putBoolean("matchContacts",on).apply()
        loadDirectory()
        publish(if(!contactsOn)"通讯录匹配已关闭" else "可匹配联系人 "+directory.size+" 位")
    }
    private fun archiveChanged(){
        customers=index.profiles();summaries=index.summaries();publish("客户档案已更新")
    }
    fun saveProfile(p:Customer,id:String?)=submit{
        if(id!=null)require(catalog.snapshot().items.any{it.id==id&&it.stage==Stage.DONE}){"稿件已变化"}
        index.saveCustomer(p,id);archiveChanged()
    }
    fun link(id:String,customer:String)=submit{
        require(catalog.snapshot().items.any{it.id==id&&it.stage==Stage.DONE}){"稿件已变化"}
        index.bind(id,customer);archiveChanged()
    }
    private val customerTimeline by lazy { CustomerTimeline(File(ctx.noBackupFilesDir,"customer-timelines")) }
    fun forgetProfile(uid:String)=submit{
        customerTimeline.remove(uid)
        index.forgetCustomer(uid);archiveChanged()
    }
    internal fun readTimeline(uid:String,reply:(TimelineView?)->Unit)=submit{
        reply(runCatching{require(customers.containsKey(uid));customerTimeline.read(uid)}.getOrNull())
    }
    internal fun importTimelineExample(uid:String,reply:(Int?)->Unit)=submit{
        reply(runCatching{require(customers.containsKey(uid));customerTimeline.importExamples(uid)}.getOrNull())
    }
    internal fun saveTimelineFollowUp(uid:String,key:TimelineKey,note:TimelineFollowUp?,reply:(Boolean)->Unit)=submit{
        reply(runCatching{
            require(customers.containsKey(uid))
            if(key.source==TimelineOrigin.RECORDING){
                require(summaries[key.sourceId]?.uid==uid&&state.snapshot.items.any{it.id==key.sourceId&&it.stage==Stage.DONE})
            }
            customerTimeline.followUp(uid,key,note)
        }.isSuccess)
    }
    internal fun appendFollowUp(uid:String,key:TimelineKey,before:TimelineFollowUp?,note:String,reply:(Boolean)->Unit)=submit{
        reply(runCatching{
            require(key.source==TimelineOrigin.RECORDING&&customers.containsKey(uid))
            require(summaries[key.sourceId]?.uid==uid&&state.snapshot.items.any{it.id==key.sourceId&&it.stage==Stage.DONE})
            require(customerTimeline.read(uid).followUps[key]==before){"已有备注刚刚更新"}
            customerTimeline.followUp(uid,key,TimelineFollowUp(note,false))
        }.isSuccess)
    }
    fun info(id:String,callback:(Long,Long)->Unit)=submit{
        callback(index.firstSeen(id),catalog.result(id).lastModified())
    }
    private var indexed=false
    private fun syncIndex(){
        val done=catalog.snapshot().items.filter{it.stage==Stage.DONE}.map{it.id}.toSet()
        customers=index.profiles()
        val current=index.summaries()
        for(id in current.keys-done)index.remove(id)
        for(id in done-current.keys)index.index(id,JSONObject(catalog.read(id)))
        index.auto(catalog.snapshot().items.filter{it.stage==Stage.DONE})
        summaries=index.summaries()
        indexed=true
    }
    private fun update(id:String,d:JSONObject){
        indexed=false
        index.index(id,d)
        index.auto(catalog.snapshot().items.filter{it.id==id})
        summaries=index.summaries()
        indexed=true
    }
    fun search(q:String,reply:(Map<String,String>)->Unit)=submit{reply(index.search(q))}
    fun tag(id:String,field:String,value:String)=submit{
        require(catalog.snapshot().items.any{it.id==id&&it.stage==Stage.DONE})
        index.set(id,field,value);summaries=index.summaries();publish("已保存")
    }
    private fun changeDocument(id:String,action:()->Unit)=documents.change(id){safely(action)}
    fun edit(id:String,json:String)=changeDocument(id){
        val d=JSONObject(json);catalog.edit(id,json);update(id,d);publish("当前稿已保存，机器原稿已保留")
    }
    fun remove(id:String)=changeDocument(id){
        val t=catalog.snapshot().items.firstOrNull{it.id==id}?:return@changeDocument
        require(t.stage==Stage.DONE||t.shared&&t.stage in listOf(Stage.FAILED,Stage.SKIPPED)){"录音状态已改变"}
        if(t.shared)audioStore(t.file.uri).discard(t.file.uri)
        catalog.remove(id);index.remove(id);summaries=index.summaries()
        prefs.edit().remove("pos$id").apply()
        publish(if(t.shared)"已删除听叙中的导入副本，来源录音不变" else "已删除本机稿件，原录音保留")
    }
    fun saveSingle(uri:Uri,name:String,original:String,json:String,reply:(String)->Unit)=submit{
        try{
            val id=catalog.saveSingle(AudioFile(uri.toString(),name,0,System.currentTimeMillis()),original)
            if(original!=json)catalog.edit(id,json)
            update(id,JSONObject(json));publish("转写稿已存入录音页");reply(id)
        }catch(e:Exception){reply("");throw e}
    }
    fun read(id:String,original:Boolean=false,callback:(JSONObject?)->Unit)=documents.read(id){
        callback(runCatching{JSONObject(catalog.readPublished(state.snapshot,id,original))}.getOrNull())
    }
    private data class ScanReading(val folder:Folder,val result:FolderScan?,
        val issue:String?=null,val capturedAt:Long=0,val state:ProviderResult=ProviderResult.OK,val millis:Long=0)
    private fun canRead(tree:Uri):Boolean=runCatching{
        val grant=Trees.root(tree)
        ctx.contentResolver.persistedUriPermissions.any{it.isReadPermission&&it.uri==grant}
    }.getOrDefault(false)

    private fun expireBackground(){
        if(backgroundToken!=null&&android.os.SystemClock.elapsedRealtime()>=expires){
            if(!userFront()&&session==null)interrupted=current
            finishBackground()
        }
    }

    private fun scan(returned:Boolean=false,reopened:Boolean=false,kick:ScanKick=ScanKick.OTHER){
        if(returned)returnScanPending=true
        if(reopened)reopenScanPending=true
        expireBackground()
        if(!active()){
            reportRefresh(false,"请回到应用后再扫描。")
            return
        }
        if(scanLane.running)return
        val generation=folderGeneration
        val folders=catalog.snapshot().folders.filterValues{it.enabled}
        if(folders.isEmpty()){
            returnScanPending=false;reopenScanPending=false
            if(!indexed)syncIndex()
            if(backgroundToken!=null)finishBackground()
            publish()
            reportRefresh(true,"还没有开启录音来源。请先在设置中选择录音文件夹。")
            return
        }
        val returnedNow=returnScanPending
        val reopenedNow=reopenScanPending
        returnScanPending=false;reopenScanPending=false
        val behind=!userFront()
        val label=trace()
        val dark=screenOff()
        val scanBegan=executionPoint()
        val requested=System.currentTimeMillis()
        scanStartedElapsed=android.os.SystemClock.elapsedRealtime()
        val measure=session!=null||backgroundToken!=null||kick==ScanKick.MANUAL
        val cycle=if(measure)"扫描="+(sessionTag?:"regular")+"-"+(++cycleCount) else ""
        val started=java.util.concurrent.atomic.AtomicLong()
        if(measure)diary.scanStarted("$cycle 请求@$requested "+kick.label+" "+scanBegan.trace)
        scanLane.start(read={
            started.set(System.currentTimeMillis())
            if(measure)diary.scanStarted("$cycle 请求@$requested 开始@"+started.get()+" "+kick.label+" "+scanBegan.trace)
            folders.mapValues{(origin,f)->
                val entered=android.os.SystemClock.elapsedRealtime()
                val tree=Uri.parse(f.tree)
                val signal=CancellationSignal()
                val measured=try{
                    providerReads.read(origin,70_000L,onTimeout={signal.cancel()}){
                        if(!canRead(tree))ScanReading(f,null,"授权已失效，请重新选择文件夹",state=ProviderResult.GRANT)
                        else ScanReading(f,Trees.list(ctx,tree,signal),capturedAt=System.currentTimeMillis())
                    }
                }catch(e:Exception){
                    val (state,message)=when(e){
                        is ProviderReadDeadline->ProviderResult.DEADLINE to "读取目录超时。可以继续处理其他来源，稍后再试"
                        is ProviderReadInFlight->ProviderResult.IN_FLIGHT to "目录提供方仍未退出上次读取；暂不重复读取"
                        is SecurityException->ProviderResult.GRANT to "读取权限失效，请重新授权"
                        is java.io.FileNotFoundException->ProviderResult.MISSING to "找不到目录，请重新选择"
                        else->ProviderResult.ERROR to "目录暂不可读，请检查位置或重新授权"
                    }
                    ScanReading(f,null,message,state=state)
                }
                measured.copy(millis=android.os.SystemClock.elapsedRealtime()-entered).also{r->
                    if(measure)android.util.Log.i("TXPipeline","$cycle 提供方 "+origin.title+" "+r.state.label+
                        " · "+r.millis+"ms"+(r.result?.let{" · 可读录音 "+it.files.size}?: ""))
                }
            }
        },finish={out->safely{
            var summary="未提交清单"
            try{
                expireBackground()
                when{
                    !active()->{summary="会话已停止；未提交清单";reportRefresh(false,"请回到应用后再扫描。")}
                    folderGeneration!=generation->{
                        summary="目录已切换；旧结果未提交"
                        if(returnedNow)returnScanPending=true
                        if(reopenedNow)reopenScanPending=true
                        scan()
                    }
                    else->{
                        val readings=out.getOrThrow()
                        completeScan(readings,returnedNow,reopenedNow,behind,label,dark,scanBegan)
                        summary=readings.entries.joinToString("；"){(o,r)->
                            o.title+r.state.label+" "+r.millis+"ms"+(r.result?.let{" / "+it.files.size+" 条"}?: "")
                        }
                        if(refreshReplies.isNotEmpty())reportRefresh(false,folders.keys.joinToString("\n\n"){o->
                            o.title+"："+(errors[o]?:sourceDetails[o]?:"尚未完成，请重试")
                        })
                        if(returnScanPending)scan(kick=ScanKick.RETURN)
                    }
                }
            }catch(e:Exception){
                if(backgroundToken!=null)finishBackground()
                reportRefresh(false,"扫描未完成。请检查录音目录权限或稍后重试。")
                throw e
            }finally{
                if(measure)diary.scanFinished(cycle,"$cycle 请求@$requested 开始@"+started.get()+" 结束@"+System.currentTimeMillis()+
                    " "+kick.label+" "+executionPoint().trace+" · "+summary)
                if(session!=null&&pendingHint!=null)requestHint(requireNotNull(pendingHint))
            }
        }})
    }

    private fun completeScan(reads:Map<Origin,ScanReading>,returned:Boolean,reopened:Boolean,behind:Boolean,label:String,dark:Boolean,
                             scanBegan:ExecutionPoint){
        if(!indexed)syncIndex()
        val scanned=mutableSetOf<Origin>()
        val before=catalog.snapshot()
        val previous=before.items.size
        val enabled=reads.size
        for((o,reading) in reads){
            if(before.folders[o]!=reading.folder)continue
            val result=reading.result
            val issue=if(result!=null&&!canRead(Uri.parse(reading.folder.tree)))"授权已失效，请重新选择文件夹" else reading.issue
            if(issue!=null||result==null){
                val reason=issue?:"目录暂不可读，请检查位置或重新授权"
                if(errors[o]!=reason)diary.log(o.title+" · "+reason)
                errors[o]=reason;continue
            }
            catalog.observe(o,result.files,reading.capturedAt,reopened=reopened&&!behind)
            sourceDetails[o]=result.description()
            errors.remove(o)
            times[o]=reading.capturedAt;scanned.add(o)
        }
        val after=catalog.snapshot().items
        val near=System.currentTimeMillis()+6000
        awaitingStability=after.any{it.origin in scanned&&it.stage==Stage.SETTLING&&!it.manual&&!it.file.partial&&it.file.size>0&&it.retryAt<=near}
        if(after.size!=previous||after.indices.any{after[it].id!=before.items[it].id}){
            val seen=before.items.map{it.id}.toHashSet()
            index.discovered(after.filter{it.id !in seen},System.currentTimeMillis())
        }
        val oldStages=before.items.associate{it.id to it.stage}
        val inspected=executionPoint()
        val discoveryPoint=inspected.copy(stable=inspected.stable&&inspected==scanBegan)
        for(t in after){
            if(t.id !in oldStages && t.stage==Stage.SETTLING){
                rememberDiscovery(t.id,TimedPoint(reads[t.origin]?.capturedAt?:System.currentTimeMillis(),discoveryPoint))
                audit(t,"扫描发现",discoveryPoint)
                audit(t,when{
                    t.file.partial->"等待稳定：提供方正在写入"
                    t.file.size==0L->"等待稳定：当前空文件"
                    t.file.size<0L->"等待稳定：未报告文件大小"
                    else->"等待稳定：需要再次核对文件"
                },discoveryPoint)
            }
            if(t.stage==Stage.QUEUED&&oldStages[t.id]!=Stage.QUEUED)audit(t,"入队")
        }
        if(enabled>0&&scanned.size==enabled){
            lastScan=System.currentTimeMillis();diary.mark("scan",lastScan)
            val diff=catalog.snapshot().items.size-previous
            val delta=if(diff==0)"" else " · 清单变化 "+diff
            if(behind&&!userFront()){
                val first=diary.background==0L || (dark&&diary.locked==0L)
                if(first||diff!=0||lastScan-diary.background>=60000||backgroundToken!=null)
                    diary.log(label+"扫描成功"+delta)
                diary.mark("background",lastScan)
                if(dark&&screenOff())diary.mark("locked",lastScan)
            }else if(returned&&!behind){
                diary.mark("catchup",lastScan);diary.log("返回前台补扫成功"+delta)
            }else if(diff!=0)diary.log(label+"扫描"+delta)
        }
        val allow=historyWait()==null
        if(currentManual&&!allow)interrupted=current
        if(active()&&current==null){
            val job=catalog.claim(scanned,allow,allowShared=userFront())
            if(job!=null)start(job)
            else if(backgroundToken!=null&&catalog.snapshot().items.none{
                it.origin in scanned && it.stage==Stage.SETTLING && (!it.manual||allow) &&
                it.file.size>0&&!it.file.partial&&it.retryAt<=lastScan+10000})finishBackground()
        }
        publish()
    }
    private fun start(job:Item){
        audit(job,"认领任务")
        val observation=discovered[job.id]
        current=job.id;currentManual=job.manual;cancelId=null;interrupted=null
        progress=if(job.shared)"等待本机转写引擎" else "准备中"
        asr.execute{
            var text:String?=null
            var failure=""
            var retry=false
            var began:ExecutionPoint?=null
            var analyzed:ExecutionPoint?=null
            var beganAt=0L
            var analyzedAt=0L
            try{
                val source=checkNotNull(audioUri(job)){"导入副本不存在，请重新分享"}
                fun checkSource(){
                    if(job.shared)check(audioStore(job.file.uri).committed(job.file.uri)?.same(job.file)==true){"导入副本不存在，请重新分享"}
                    else check(Trees.matches(ctx,job.file)){"录音已变化，请重新扫描"}
                }
                checkSource()
                var engineStarted=false
                var recognizing=false
                val result=LocalEngine.run(ctx,source,job.origin.people,0){p,s->
                    val keep=cancelId!=job.id&&interrupted!=job.id
                    if(keep){
                        if(!engineStarted){
                            engineStarted=true
                            val point=executionPoint()
                            began=point;beganAt=System.currentTimeMillis()
                            audit(job,"开始转写",point)
                            if(job.shared)android.util.Log.i("TXShare","本机引擎已启动 "+job.id.take(8))
                        }
                        if(job.shared&&!recognizing&&s=="准备识别"){
                            recognizing=true
                            android.util.Log.i("TXShare","解码完成并进入识别 "+job.id.take(8))
                        }
                        progress="$s · $p%"
                    }
                    keep
                }
                checkSource()
                check(result.getJSONArray("turns").length()>0){"未识别到语音"}
                text=result.toString()
                analyzed=executionPoint();analyzedAt=System.currentTimeMillis()
            }catch(e:Exception){
                retry=e is java.io.IOException || e is SecurityException
                failure=if(e is SecurityException)"读取权限失效" else e.message?.take(90)?:"无法处理此录音"
            }
            submit{
                try{
                    when{
                        cancelId==job.id->catalog.finish(job.id,null,cancel=true)
                        interrupted==job.id->catalog.defer(job.id,false,System.currentTimeMillis(),"等待恢复")
                        retry->catalog.defer(job.id,true,System.currentTimeMillis(),failure)
                        else->catalog.finish(job.id,text,failure)
                    }
                }
                catch(e:Exception){
                    catalog.finish(job.id,null,"结果保存失败，请检查剩余空间后重试")
                }finally{current=null;currentManual=false;progress="";cancelId=null}
                val finalStage=catalog.snapshot().items.firstOrNull{it.id==job.id}?.stage
                if(finalStage==Stage.DONE){
                    val now=System.currentTimeMillis()
                    diary.mark("done",now)
                    val committed=executionPoint()
                    val classification=completionKind(job.recoveryMark,began,analyzed,committed,observation?.sample)
                    val event=when(classification){
                        CompletionKind.LOCKED_CONTINUOUS->{diary.mark("lockedContinuous",now);"转写完成"}
                        CompletionKind.LOCKED_PERIODIC->{diary.mark("lockedPeriodic",now);"转写完成"}
                        CompletionKind.REOPENED->{diary.mark("recovered",now);"重开补转完成"}
                        CompletionKind.RECOVERED_BACKGROUND->{diary.mark("recoveredBackground",now);"中断任务恢复完成"}
                        CompletionKind.SCREEN_UNVERIFIED->"跨状态完成（未验证为锁屏）"
                        CompletionKind.NORMAL->"转写完成"
                    }
                    diary.saveEvidence(EvidenceTrace(evidenceToken(job.file.name,job.id),observation?.at?:0L,observation?.sample,
                        beganAt,began,analyzedAt,analyzed,now,committed,classification))
                    audit(job,event,committed)
                }
                if(finalStage==Stage.DONE||finalStage==Stage.REMOVED||finalStage==null)discovered.remove(job.id)
                diary.log((if(active())trace() else "已离开")+" · "+job.sourceLabel+" · "+(finalStage?.label?:"文件变化"))
                if(text!=null&&catalog.snapshot().items.any{it.id==job.id&&it.stage==Stage.DONE})update(job.id,JSONObject(text))
                publish()
                if(active()){kickShared();scan(kick=ScanKick.AFTER)}
            }
        }
    }
}
