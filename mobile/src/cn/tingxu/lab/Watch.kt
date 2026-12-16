package cn.tingxu.lab

import android.content.Context
import android.content.Intent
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
            val native=Native(report)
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
            val result=JSONObject(String(native.analyze(models.path,audio.path,ch,people,actualMode),Charsets.UTF_8))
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
    fun list(ctx:Context,tree:Uri):FolderScan{
        if(tree.pathSegments.size==4){
            ctx.contentResolver.query(tree,arrayOf(Col.COLUMN_MIME_TYPE),null,null,null).use{c->
                require(c!=null&&c.moveToFirst()&&c.getString(0)==Col.MIME_TYPE_DIR){"子目录不存在，请先生成一段录音再接入"}
            }
        }
        val children=Docs.buildChildDocumentsUriUsingTree(tree,id(tree))
        return requireNotNull(ctx.contentResolver.query(children,fields,null,null,null)){"目录暂不可用"}.use{c->
            val files=ArrayList<AudioFile>()
            var otherFiles=0
            var subfolders=0
            while(c.moveToNext()){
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
    private var folderGeneration=0L
    private var returnScanPending=false
    private val refreshReplies=mutableListOf<(Boolean,String)->Unit>()
    private val asr=Executors.newSingleThreadExecutor()
    private val importer=Executors.newSingleThreadExecutor()
    private val shares by lazy {SharedRecordings(File(ctx.noBackupFilesDir,"shared-recordings-v1"))}
    private val catalog by lazy {Catalog(File(ctx.noBackupFilesDir,"transcripts"))}
    private val errors=mutableMapOf<Origin,String>()
    private var lastScan=0L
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
    @Volatile var scheduled=false
        private set
    private var backgroundToken:Any?=null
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
    private var session:Any?=null
    private fun active()=foreground!=null||backgroundToken!=null||session!=null
    fun listen(owner:Any,end:Long)=submit{
        session=owner;until=end;diary.session(true);diary.log("持续扫描已开启")
        scan()
    }
    fun failedSession()=submit{
        diary.log("持续扫描启动失败");publish("无法启动，请检查通知与后台限制")
    }
    fun unlisten(owner:Any,reason:String)=submit{
        if(session===owner){
            session=null;until=0L;diary.session(false);diary.log(reason)
            if(!active())interrupted=current
            publish(reason)
        }
    }
    private fun mode()=when{
        foreground!=null->"前台"
        session!=null->"持续"
        else->"定期"
    }
    private fun screenOff()=!ctx.getSystemService(android.os.PowerManager::class.java).isInteractive
    private fun trace()=mode()+if(screenOff())"息屏" else "亮屏"
    private fun refreshPlan(){
        val on=catalog.snapshot().folders.values.any{it.enabled}
        val had=ctx.getSystemService(android.app.job.JobScheduler::class.java).getPendingJob(4319)!=null
        schedule()
        if(on&&!had){
            lostPlan=System.currentTimeMillis()
            prefs.edit().putLong("lostPlan",lostPlan).apply()
            diary.log("进入前台时未找到原扫描计划，已尝试恢复")
        }
        if(on&&!had)diary.log(if(scheduled)"扫描计划已重新登记" else "扫描计划登记失败")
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
    private fun schedule(){
        scheduled=runCatching{ScanJob.schedule(ctx,catalog.snapshot().folders.values.any{it.enabled})}.getOrDefault(false)
    }
    fun background(token:Any,done:()->Unit)=submit{
        backgroundToken=token;completion=done;diary.log("系统已派发定期扫描")
        expires=android.os.SystemClock.elapsedRealtime()+8*60000
        try{scan()}catch(e:Exception){finishBackground();throw e}
    }
    private fun finishBackground(){
        val callback=completion
        completion=null;backgroundToken=null;callback?.invoke()
    }
    fun stopBackground(token:Any)=submit{
        if(token===backgroundToken){
            if(foreground==null&&session==null)interrupted=current
            completion=null;backgroundToken=null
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
        serial.scheduleWithFixedDelay({if(active())safely{kickShared();scan()}},6,6,TimeUnit.SECONDS)
    }
    private var firstOpen=true
    private val recovery by lazy{prefs.getStringSet("returnJobs",emptySet()).orEmpty().toMutableSet()}
    private fun saveRecovery(){prefs.edit().putStringSet("returnJobs",recovery.toSet()).apply()}
    private fun audit(t:Item,event:String){
        val token=Regex("""^tx051-([ab]-[0-9]{10,13})[.]wav$""").matchEntire(t.file.name)?.groupValues?.get(1)?:t.id.take(8)
        val locked=ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        diary.log("样本=$token $event "+trace()+" 锁屏=$locked")
    }
    fun attach(owner:Any){foreground=owner;submit{
        diary.log((if(firstOpen)"进程首次打开" else "返回前台")+" "+trace())
        if(firstOpen){
            // Recover atomically committed copies from shares whose original grant is gone.
            catalog.acceptShared(shares.inventory(),reconcile=true)
            firstOpen=false
            publish()
        }
        kickShared();refreshPlan();scan(true);loadDirectory();publish()}}
    fun detach(owner:Any){if(foreground===owner)foreground=null}
    fun refresh(reply:(Boolean,String)->Unit)=submit{
        refreshReplies.add(reply)
        try{scan()}catch(e:Exception){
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
        val result=Trees.list(ctx,tree)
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
        return if(item.shared)shares.local(item.file.uri)?.let{Uri.fromFile(it)} else Uri.parse(item.file.uri)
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
    private fun kickShared(){
        if(foreground!=null&&current==null)catalog.claim(emptySet(),allowShared=true)?.let{start(it)}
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
    @Volatile var lostPlan=prefs.getLong("lostPlan",0)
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
    fun forgetProfile(uid:String)=submit{index.forgetCustomer(uid);archiveChanged()}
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
        if(t.shared)shares.discard(t.file.uri)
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
    private data class ScanReading(val folder:Folder,val result:FolderScan?,val issue:String?=null,val capturedAt:Long=0)
    private fun canRead(tree:Uri):Boolean=runCatching{
        val grant=Trees.root(tree)
        ctx.contentResolver.persistedUriPermissions.any{it.isReadPermission&&it.uri==grant}
    }.getOrDefault(false)

    private fun expireBackground(){
        if(backgroundToken!=null&&android.os.SystemClock.elapsedRealtime()>=expires){
            if(foreground==null&&session==null)interrupted=current
            finishBackground()
        }
    }

    private fun scan(returned:Boolean=false){
        if(returned)returnScanPending=true
        expireBackground()
        if(!active()){
            reportRefresh(false,"请回到应用后再扫描。")
            return
        }
        if(scanLane.running)return
        val generation=folderGeneration
        val folders=catalog.snapshot().folders.filterValues{it.enabled}
        if(folders.isEmpty()){
            returnScanPending=false
            if(!indexed)syncIndex()
            if(backgroundToken!=null)finishBackground()
            publish()
            reportRefresh(true,"还没有开启录音来源。请先在设置中选择录音文件夹。")
            return
        }
        val returnedNow=returnScanPending
        returnScanPending=false
        val behind=foreground==null
        val label=trace()
        val dark=screenOff()
        scanLane.start(read={
            folders.mapValues{(_,f)->
                val tree=Uri.parse(f.tree)
                if(!canRead(tree))ScanReading(f,null,"授权已失效，请重新选择文件夹")
                else try{ScanReading(f,Trees.list(ctx,tree),capturedAt=System.currentTimeMillis())}
                catch(e:Exception){
                    ScanReading(f,null,when(e){
                        is SecurityException->"读取权限失效，请重新授权"
                        is java.io.FileNotFoundException->"找不到目录，请重新选择"
                        else->"目录暂不可读，请检查位置或重新授权"
                    })
                }
            }
        },finish={out->safely{
            try{
                expireBackground()
                when{
                    !active()->reportRefresh(false,"请回到应用后再扫描。")
                    folderGeneration!=generation->{
                        if(returnedNow)returnScanPending=true
                        scan()
                    }
                    else->{
                        completeScan(out.getOrThrow(),returnedNow,behind,label,dark)
                        if(refreshReplies.isNotEmpty())reportRefresh(false,folders.keys.joinToString("\n\n"){o->
                            o.title+"："+(errors[o]?:sourceDetails[o]?:"尚未完成，请重试")
                        })
                        if(returnScanPending)scan()
                    }
                }
            }catch(e:Exception){
                if(backgroundToken!=null)finishBackground()
                reportRefresh(false,"扫描未完成。请检查录音目录权限或稍后重试。")
                throw e
            }
        }})
    }
    private fun completeScan(reads:Map<Origin,ScanReading>,returned:Boolean,behind:Boolean,label:String,dark:Boolean){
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
            catalog.observe(o,result.files,reading.capturedAt)
            sourceDetails[o]=result.description()
            errors.remove(o)
            times[o]=reading.capturedAt;scanned.add(o)
        }
        val after=catalog.snapshot().items
        if(after.size!=previous||after.indices.any{after[it].id!=before.items[it].id}){
            val seen=before.items.map{it.id}.toHashSet()
            index.discovered(after.filter{it.id !in seen},System.currentTimeMillis())
        }
        val oldStages=before.items.associate{it.id to it.stage}
        val priorRecovery=recovery.size
        for(t in after){
            if(t.id !in oldStages && t.stage==Stage.SETTLING){
                audit(t,"扫描发现")
                if(returned&&!behind)recovery.add(t.id)
            }
            if(t.stage==Stage.QUEUED&&oldStages[t.id]!=Stage.QUEUED)audit(t,"入队")
        }
        if(priorRecovery!=recovery.size||recovery.isNotEmpty()){
            val changed=recovery.retainAll(after.filter{!it.manual&&it.stage in listOf(Stage.RUNNING,Stage.SETTLING,Stage.QUEUED)}.map{it.id}.toSet())
            if(changed||priorRecovery!=recovery.size)saveRecovery()
        }
        if(enabled>0&&scanned.size==enabled){
            lastScan=System.currentTimeMillis();diary.mark("scan",lastScan)
            val diff=catalog.snapshot().items.size-previous
            val delta=if(diff==0)"" else " · 清单变化 "+diff
            if(behind&&foreground==null){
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
            val job=catalog.claim(scanned,allow,allowShared=foreground!=null)
            if(job!=null)start(job)
            else if(backgroundToken!=null&&catalog.snapshot().items.none{
                it.origin in scanned && it.stage==Stage.SETTLING && (!it.manual||allow) &&
                it.file.size>0&&!it.file.partial&&it.retryAt<=lastScan+10000})finishBackground()
        }
        publish()
    }
    private fun start(job:Item){
        audit(job,"开始转写")
        current=job.id;currentManual=job.manual;cancelId=null;interrupted=null
        progress=if(job.shared)"等待本机转写引擎" else "准备中"
        asr.execute{
            var text:String?=null
            var failure=""
            var retry=false
            try{
                val source=checkNotNull(audioUri(job)){"导入副本不存在，请重新分享"}
                fun checkSource(){
                    if(job.shared)check(shares.committed(job.file.uri)?.same(job.file)==true){"导入副本不存在，请重新分享"}
                    else check(Trees.matches(ctx,job.file)){"录音已变化，请重新扫描"}
                }
                checkSource()
                var engineStarted=false
                var recognizing=false
                val result=LocalEngine.run(ctx,source,job.origin.people,0){p,s->
                    val keep=cancelId!=job.id&&interrupted!=job.id
                    if(keep){
                        if(job.shared&&!engineStarted){
                            engineStarted=true
                            android.util.Log.i("TXShare","本机引擎已启动 "+job.id.take(8))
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
                    val back=recovery.remove(job.id)&&!job.manual
                    if(back){diary.mark("recovered",now);saveRecovery()}
                    audit(job,if(back)"重开补转完成" else "转写完成")
                }
                diary.log((if(active())trace() else "已离开")+" · "+job.sourceLabel+" · "+(finalStage?.label?:"文件变化"))
                if(text!=null&&catalog.snapshot().items.any{it.id==job.id&&it.stage==Stage.DONE})update(job.id,JSONObject(text))
                publish()
                if(active()){kickShared();scan()}
            }
        }
    }
}
