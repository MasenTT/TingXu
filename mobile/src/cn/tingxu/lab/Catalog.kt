package cn.tingxu.lab

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.util.UUID
import java.util.concurrent.Executor

enum class Origin(val title:String,val folder:String,val people:Int) {
    RECORDER("普通录音","MIUI/sound_recorder",0),
    PHONE("电话录音","MIUI/sound_recorder/call_rec",2),
    WECHAT("微信通话","MIUI/sound_recorder/app_rec",0)
}
data class FolderScan(val files: List<AudioFile>, val otherFiles: Int, val subfolders: Int) {
    fun description(): String = when {
        files.isNotEmpty() -> "已发现 "+files.size+" 条录音"
        subfolders > 0 -> "当前目录没有可识别的录音，有 "+subfolders+" 个子文件夹。请直接选择录音所在的文件夹。"
        otherFiles > 0 -> "当前目录有 "+otherFiles+" 个文件，但格式未被识别。请核对是否为 MP3、M4A、AAC、WAV 等录音文件。"
        else -> "当前目录为空。请在小米录音机新录一段，再到文件管理确认保存位置。"
    }
}

fun historyWaitReason(paused:Boolean, onlyCharging:Boolean, charging:Boolean):String? = when {
    paused -> "补转已暂停"
    onlyCharging && !charging -> "等待充电"
    else -> null
}

enum class Stage(val label:String) {
    HISTORY("历史"), SETTLING("等待写入完成"), QUEUED("排队中"), RUNNING("转写中"),
    DONE("已完成"), FAILED("未完成"), SKIPPED("已取消"), REMOVED("已删稿")
}
data class Folder(val tree:String,val name:String,val enabled:Boolean,val baseline:Boolean)
data class AudioFile(val uri:String,val name:String,val size:Long,val modified:Long,val partial:Boolean=false) {
    fun same(other:AudioFile)=uri==other.uri && size==other.size && modified==other.modified
    companion object {
        fun supported(name:String,mime:String):Boolean {
            val n=name.lowercase()
            return !n.startsWith(".") && n.substringAfterLast('.',"") in
                setOf("mp3","m4a","aac","amr","wav","flac","opus","ogg","3gp","3gpp","mp4","m4b","awb","mka","oga","aif","aiff","caf") &&
                (mime.startsWith("audio/")||mime=="video/mp4"||mime=="video/3gpp"||mime=="application/octet-stream"||mime.isBlank())
        }
    }
}
data class Item(val id:String,val origin:Origin,val file:AudioFile,val stage:Stage,val since:Long,
                val note:String="",val present:Boolean=true,
                val manual:Boolean=false,val failures:Int=0,val retryAt:Long=0,val standalone:Boolean=false){
    val shared=standalone&&SharedRecordings.digest(file.uri)!=null
    internal val recoveryMark get()=RecoveryMark.from(note)
    val sourceLabel get()=when{shared&&file.uri.startsWith(SharedRecordings.MIC_PREFIX)->"应用内录音";shared->"分享导入";standalone->"手动导入";else->origin.title}
}
data class Snapshot(val folders:Map<Origin,Folder>,val items:List<Item>)

// Full SAF scans and catalog writes share a single writer. A saved manuscript
// is an atomic file: only a pending edit/deletion of that same ID must fence
// a new read. Keep the most recent write token so back-to-back edits stay ordered.
internal class SavedDocumentLane(private val writer:Executor,private val reader:Executor){
    private val changes=mutableMapOf<String,Any>()
    @Synchronized fun change(id:String,action:()->Unit){
        val token=Any()
        changes[id]=token
        writer.execute{
            try{action()}finally{synchronized(this){changes.remove(id,token)}}
        }
    }
    @Synchronized fun read(id:String,action:()->Unit){
        val lane=if(id in changes)writer else reader
        lane.execute(action)
    }
}

// Start and finish on the same serial writer. Potentially blocking provider
// reads never hold that writer; completion is published there exactly once.
internal class DirectoryReadLane(private val reader:Executor,private val writer:Executor){
    var running=false
        private set

    fun <T> start(read:()->T,finish:(Result<T>)->Unit):Boolean {
        if(running)return false
        running=true
        try{
            reader.execute{
                val result=runCatching(read)
                writer.execute{running=false;finish(result)}
            }
        }catch(e:java.util.concurrent.RejectedExecutionException){
            running=false
            throw e
        }
        return true
    }
}

// Single writer on the catalog executor. Do not publish an in-memory change until the disk commit succeeds.
class Catalog(private val root:File) {
    private val db=File(root,"catalog-v1")
    private val folders=linkedMapOf<Origin,Folder>()
    private val items=linkedMapOf<String,Item>()
    private fun write(file:File,body:(DataOutputStream)->Unit){
        val tmp=File(root,file.name+".part")
        try {
            FileOutputStream(tmp).use { out->
                val data=DataOutputStream(out.buffered())
                body(data);data.flush();out.fd.sync()
            }
            Files.move(tmp.toPath(),file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        }finally{tmp.delete()}
    }
    private var dirty=false
    internal var restoredResults=0
        private set
    init {
        check(root.isDirectory||root.mkdirs()){"无法创建本地任务目录"}
        if(db.exists())DataInputStream(db.inputStream().buffered()).use{d->
            val version=d.readInt();check(version in 0x54583031..0x54583033)
            repeat(d.readInt()){
                folders[Origin.valueOf(d.readUTF())]=Folder(d.readUTF(),d.readUTF(),d.readBoolean(),d.readBoolean())
            }
            repeat(d.readInt()){
                val id=UUID.fromString(d.readUTF()).toString()
                val source=Origin.valueOf(d.readUTF())
                val f=AudioFile(d.readUTF(),d.readUTF(),d.readLong(),d.readLong(),d.readBoolean())
                val stage=Stage.valueOf(d.readUTF())
                val base=Item(id,source,f,stage,d.readLong(),d.readUTF(),d.readBoolean())
                val item=if(version==0x54583031)base else base.copy(manual=d.readBoolean(),failures=d.readInt(),retryAt=d.readLong(),standalone=version>=0x54583033&&d.readBoolean())
                items[id]=when {
                    stage==Stage.RUNNING&&result(id).isFile -> {
                        restoredResults++;item.copy(stage=Stage.DONE,note=RecoveryMark.RESULT.note())
                    }
                    stage==Stage.RUNNING&&item.shared -> item.copy(stage=Stage.QUEUED,note=RecoveryMark.CONTINUE.note())
                    stage==Stage.RUNNING -> item.copy(stage=Stage.SETTLING,since=0,note=RecoveryMark.CONTINUE.note("重新检查原录音"))
                    !item.manual&&stage in listOf(Stage.SETTLING,Stage.QUEUED)&&item.recoveryMark==RecoveryMark.NONE ->
                        item.copy(note=RecoveryMark.CONTINUE.note(item.note))
                    stage==Stage.DONE && !result(id).isFile -> item.copy(stage=Stage.FAILED,note="本地结果缺失")
                    else -> item
                }
                if(items[id]!=item)dirty=true
            }
            check(d.read()==-1)
        }
        if(dirty)commit{}
        root.listFiles()?.forEach{f->
            if(f.name.endsWith(".part"))f.delete()
            if(f.extension=="json"||f.extension=="edit"){
                val t=items[f.nameWithoutExtension]
                if(t==null||t.stage==Stage.REMOVED)f.delete()
            }
        }
    }
    fun snapshot()=Snapshot(folders.toMap(),items.values.toList())
    fun result(id:String)=File(root,UUID.fromString(id).toString()+".json")
    fun draft(id:String)=File(root,UUID.fromString(id).toString()+".edit")
    fun read(id:String,original:Boolean=false):String{
        check(items[id]?.stage==Stage.DONE)
        return readFile(id,original)
    }
    // Reader thread: inspect only the immutable published state, never the live map.
    internal fun readPublished(snapshot:Snapshot,id:String,original:Boolean=false):String{
        check(snapshot.items.any{it.id==id&&it.stage==Stage.DONE})
        return readFile(id,original)
    }
    private fun readFile(id:String,original:Boolean):String{
        return (if(!original&&draft(id).isFile)draft(id) else result(id)).readText()
    }
    fun edit(id:String,text:String){
        check(items[id]?.stage==Stage.DONE)
        write(draft(id)){it.write(text.toByteArray())}
    }
    fun remove(id:String){
        val t=items[id]?:return
        require(t.stage==Stage.DONE||t.shared&&t.stage in listOf(Stage.FAILED,Stage.SKIPPED))
        commit{if(t.standalone)items.remove(id) else items[id]=t.copy(stage=Stage.REMOVED,note="")}
        for(f in listOf(result(id),draft(id)))if(f.exists())check(f.delete()){"删除稿件失败，请检查空间"}
    }
    fun saveSingle(file:AudioFile,text:String):String{
        val id=UUID.randomUUID().toString()
        write(result(id)){it.write(text.toByteArray())}
        try{
            commit{items[id]=Item(id,Origin.RECORDER,file,Stage.DONE,System.currentTimeMillis(),manual=true,standalone=true)}
        }catch(e:Exception){result(id).delete();throw e}
        return id
    }
    // Only atomically published share receipts are passed here. IDs are content
    // based; adopting a receipt again cannot create a second job or overwrite edits.
    internal fun acceptShared(files:Collection<AudioFile>,reconcile:Boolean=false)=commit{
        val present=files.associateBy{SharedRecordings.id(it.uri)}
        if(reconcile)for((id,t) in items.toMap())if(t.shared&&id !in present&&t.present){
            items[id]=if(t.stage==Stage.DONE)t.copy(present=false)
                else t.copy(present=false,stage=Stage.FAILED,note="导入副本不存在，请重新分享")
        }
        for((id,f) in present){
            val old=items[id]
            check(old==null||old.file.uri==f.uri){"录音编号冲突"}
            items[id]=when{
                old==null->Item(id,Origin.RECORDER,f,Stage.QUEUED,f.modified,standalone=true)
                !old.present&&old.stage==Stage.DONE->old.copy(file=f,present=true)
                !old.present->old.copy(file=f,present=true,stage=Stage.QUEUED,note="",failures=0,retryAt=0)
                else->old
            }
        }
    }
    private fun commit(change:()->Unit){
        val old=snapshot()
        try{
            change()
            if(!dirty && old.folders==folders && old.items==items.values.toList())return
            write(db){d->
                d.writeInt(0x54583033);d.writeInt(folders.size)
                for((key,f) in folders){
                    d.writeUTF(key.name);d.writeUTF(f.tree);d.writeUTF(f.name);d.writeBoolean(f.enabled);d.writeBoolean(f.baseline)
                }
                d.writeInt(items.size)
                for(t in items.values){
                    d.writeUTF(t.id);d.writeUTF(t.origin.name)
                    d.writeUTF(t.file.uri);d.writeUTF(t.file.name);d.writeLong(t.file.size)
                    d.writeLong(t.file.modified);d.writeBoolean(t.file.partial)
                    d.writeUTF(t.stage.name);d.writeLong(t.since);d.writeUTF(t.note.take(256));d.writeBoolean(t.present)
                    d.writeBoolean(t.manual);d.writeInt(t.failures);d.writeLong(t.retryAt);d.writeBoolean(t.standalone)
                }
            }
            dirty=false
        }catch(e:Exception){
            folders.clear();folders.putAll(old.folders);items.clear();old.items.forEach{items[it.id]=it};throw e
        }
    }
    // Changing the SAF grant must not manufacture a new recording or orphan edits.
    fun rebase(o:Origin,folder:Folder,remap:(String)->String)=commit{
        require(folders[o]!=null && folders.none{it.key!=o && it.value.tree==folder.tree})
        require(items.values.none{it.origin==o&&it.stage==Stage.RUNNING})
        for((key,t) in items.toMap())if(t.origin==o&&!t.standalone){
            items[key]=t.copy(file=t.file.copy(uri=remap(t.file.uri)))
        }
        folders[o]=folder.copy(baseline=!folders.getValue(o).enabled)
    }
    fun configure(o:Origin,f:Folder?)=commit{
        val prior=folders[o]
        require(f==null || folders.none{(k,x)->k!=o&&x.tree==f.tree}){"此目录已用于其他来源"}
        if(prior==f)return@commit
        val changed=prior?.tree!=f?.tree
        require(items.values.none{it.origin==o&&it.stage==Stage.RUNNING}){"请先停止该来源正在处理的任务"}
        for((id,t) in items.toMap())if(t.origin==o && !t.standalone){
            if(changed && t.stage!=Stage.DONE && t.stage!=Stage.REMOVED)items.remove(id)
            else if(changed)items[id]=t.copy(present=false)
            else if(t.stage==Stage.QUEUED||t.stage==Stage.SETTLING)items[id]=t.copy(stage=Stage.HISTORY,note="")
        }
        if(f==null)folders.remove(o) else folders[o]=f.copy(baseline=true)
    }
    // A successful first listing is the baseline. A provider may preserve old mtimes on copied files.
    fun observe(o:Origin,files:List<AudioFile>,now:Long,reopened:Boolean=false)=commit{
        val folder=folders[o]?:return@commit
        if(!folder.enabled)return@commit
        val byUri=files.associateBy{it.uri}
        val existing=HashSet<String>()
        for((id,t) in items.toMap())if(t.origin==o && !t.standalone){
            val f=byUri[t.file.uri]
            if(f==null||!f.same(t.file)){
                when(t.stage){
                    Stage.DONE,Stage.REMOVED -> if(t.present)items[id]=t.copy(present=false)
                    Stage.RUNNING -> items[id]=t.copy(present=false)
                    Stage.QUEUED,Stage.SETTLING -> if(f!=null){
                        // A growing revision must not lose its history/charging gate.
                        items[id]=t.copy(file=f,stage=Stage.SETTLING,since=now,note=t.recoveryMark.note(),retryAt=0)
                        existing.add(f.uri)
                    }else items.remove(id)
                    else -> if(f!=null && (t.stage==Stage.HISTORY||t.stage==Stage.SKIPPED)){
                        items[id]=t.copy(file=f,since=now);existing.add(f.uri)
                    }else items.remove(id)
                }
                continue
            }
            existing.add(f.uri)
            val pending=f.partial||f.size<=0
            val stage=when {
                t.stage==Stage.SETTLING && f.size<0 && !f.partial && now-t.since>=30000 -> Stage.FAILED
                t.stage==Stage.SETTLING && !pending && !t.file.partial && t.since>0 &&
                    now-t.since>=5000 && (f.modified<=0||now-f.modified>=5000) -> Stage.QUEUED
                t.stage==Stage.QUEUED && pending -> Stage.SETTLING
                else -> t.stage
            }
            items[id]=t.copy(file=f,present=true,stage=stage,
                note=if(stage==Stage.FAILED&&f.size<0)t.recoveryMark.note("目录未提供文件大小，请使用单条导入") else t.note,
                since=if(stage==Stage.SETTLING&&(f.partial||t.file.partial||t.since<=0||now<t.since))now else t.since)
        }
        for(f in byUri.values.sortedBy{it.modified})if(f.uri !in existing){
            val id=UUID.randomUUID().toString()
            val ambiguous=o==Origin.WECHAT && folder.name.equals("app_rec",true) &&
                listOf("微信","wechat","weixin","com.tencent.mm").none{f.name.contains(it,true)}
            val historical=folder.baseline||ambiguous
            items[id]=Item(id,o,f,if(historical)Stage.HISTORY else Stage.SETTLING,now,
                note=when{ambiguous->"来源待确认，请核对后补转";reopened&&!historical->RecoveryMark.REOPEN.note();else->""})
        }
        folders[o]=folder.copy(baseline=false)
    }
    fun request(ids:Set<String>,now:Long)=commit{
        for(id in ids){
            val t=items[id]?:continue
            if(t.stage !in listOf(Stage.HISTORY,Stage.FAILED,Stage.SKIPPED,Stage.REMOVED))continue
            if(t.shared){
                require(t.present){"导入副本不存在，请重新分享"}
                items[id]=t.copy(stage=Stage.QUEUED,since=now,note="",manual=false,failures=0,retryAt=0)
            }else{
                require(t.present&&folders[t.origin]?.enabled==true){"请先开启对应来源"}
                items.remove(id);items[id]=t.copy(stage=Stage.SETTLING,since=now,note="",manual=true,failures=0,retryAt=0)
            }
        }
    }
    fun claim(scanned:Set<Origin>,allowManual:Boolean=true,now:Long=System.currentTimeMillis(),allowShared:Boolean=false):Item? {
        if(items.values.any{it.stage==Stage.RUNNING})return null
        val t=items.values.asSequence().filter{
            it.stage==Stage.QUEUED&&it.present&&it.retryAt<=now&&
                if(it.shared)allowShared else (it.origin in scanned&&folders[it.origin]?.enabled==true&&(!it.manual||allowManual))
        }.minWithOrNull(compareBy<Item>({it.manual},{it.since}))?:return null
        val job=t.copy(stage=Stage.RUNNING,note=t.recoveryMark.note())
        commit{items[t.id]=job}
        return job
    }
    fun defer(id:String,retry:Boolean,now:Long,reason:String)=commit{
        val t=items[id]?:return@commit
        if(t.stage!=Stage.RUNNING)return@commit
        if(!t.present){items.remove(id);return@commit}
        val tries=t.failures+if(retry)1 else 0
        val delay=if(!retry)0L else if(tries==1)30000L else 120000L
        items[id]=t.copy(stage=when{tries>2->Stage.FAILED;t.shared->Stage.QUEUED;else->Stage.SETTLING},
            since=now,note=t.recoveryMark.note(reason),failures=tries,retryAt=now+delay)
    }
    fun cancelBatch()=commit{
        for((id,t) in items.toMap())if(t.manual && t.stage in listOf(Stage.SETTLING,Stage.QUEUED))
            items[id]=t.copy(stage=Stage.SKIPPED,note="")
    }
    fun finish(id:String,text:String?,note:String="",cancel:Boolean=false)=commit{
        val t=items[id]?:return@commit
        if(t.stage!=Stage.RUNNING && !(cancel&&t.stage in listOf(Stage.SETTLING,Stage.QUEUED)))return@commit
        if(!t.present){items.remove(id);return@commit}
        if(!cancel&&text!=null)write(result(id)){it.write(text.toByteArray())}
        items[id]=t.copy(stage=when{cancel->Stage.SKIPPED;text!=null->Stage.DONE;else->Stage.FAILED},
            note=if(cancel)note else t.recoveryMark.note(note))
    }
}
