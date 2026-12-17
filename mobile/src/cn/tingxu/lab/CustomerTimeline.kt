package cn.tingxu.lab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal enum class TimelineOrigin(val label:String){
    WECHAT_EXAMPLE("微信 · 合成"), MAIL_EXAMPLE("邮件 · 合成"), RECORDING("本机录音")
}
internal data class TimelineKey(val source:TimelineOrigin,val sourceId:String){
    init {require(sourceId.isNotBlank()&&sourceId.length<=128)}
}
internal data class TimelineEvent(val key:TimelineKey,val at:Long,val title:String,val body:String){
    init {require(at>=0&&title.isNotBlank()&&title.length<=120&&body.length<=4000)}
}
internal data class TimelineFollowUp(val note:String,val done:Boolean=false){
    init {require(note.isNotBlank()&&note.length<=300)}
}
internal data class TimelineRow(val event:TimelineEvent,val followUp:TimelineFollowUp?)
internal data class TimelineView(val events:List<TimelineEvent>,val followUps:Map<TimelineKey,TimelineFollowUp>){
    fun rows(recordings:List<TimelineEvent>,query:String):List<TimelineRow>{
        val words=query.trim().take(200).split(Regex("\\s+")).filter{it.isNotBlank()}
        return (events+recordings.filter{it.key.source==TimelineOrigin.RECORDING}).distinctBy{it.key}
            .map{TimelineRow(it,followUps[it.key])}
            .filter{row->words.all{q->listOf(row.event.title,row.event.body,row.event.key.source.label,row.followUp?.note.orEmpty()).any{it.contains(q,true)}}}
            .sortedWith(compareByDescending<TimelineRow>{it.event.at}.thenBy{it.event.key.source.name}.thenBy{it.event.key.sourceId})
    }
}

internal object TimelineExamples{
    val records=listOf(
        TimelineEvent(TimelineKey(TimelineOrigin.WECHAT_EXAMPLE,"tingxu-example-wechat-01"),1762131600000,
            "样例：确认试用安排","合成微信消息：请周三前发试用说明，先约十分钟看流程。"),
        TimelineEvent(TimelineKey(TimelineOrigin.MAIL_EXAMPLE,"tingxu-example-mail-01"),1762218000000,
            "样例：邮件确认需求","合成邮件：请把报价和数据保存期限分两项说明，周五前回复。"))
}

/** No network or account access. One atomic file per immutable customer ID. */
internal class CustomerTimeline(private val directory:File) {
    private fun file(customer:String):File{
        require(customer.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        val key=MessageDigest.getInstance("SHA-256").digest(customer.toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        return File(directory,key+".timeline")
    }
    @Synchronized fun read(customer:String):TimelineView{
        val f=file(customer)
        if(!f.exists())return TimelineView(emptyList(),emptyMap())
        return DataInputStream(f.inputStream().buffered()).use{d->
            fun key()=TimelineKey(TimelineOrigin.valueOf(d.readUTF()),d.readUTF())
            check(d.readInt()==0x54585431)
            val events=List(d.readInt().also{check(it in 0..500)}){TimelineEvent(key(),d.readLong(),d.readUTF(),d.readUTF())}
            check(events.all{it.key.source!=TimelineOrigin.RECORDING}&&events.map{it.key}.distinct().size==events.size)
            val notes=linkedMapOf<TimelineKey,TimelineFollowUp>()
            repeat(d.readInt().also{check(it in 0..1000)}){check(notes.put(key(),TimelineFollowUp(d.readUTF(),d.readBoolean()))==null)}
            check(d.read()==-1)
            TimelineView(events,notes)
        }
    }
    @Synchronized fun importExamples(customer:String):Int{
        val old=read(customer)
        val seen=old.events.map{it.key}.toSet()
        val fresh=TimelineExamples.records.filter{it.key !in seen}
        if(fresh.isNotEmpty())write(customer,old.copy(events=old.events+fresh))
        return fresh.size
    }
    @Synchronized fun followUp(customer:String,key:TimelineKey,value:TimelineFollowUp?){
        val old=read(customer)
        require(key.source==TimelineOrigin.RECORDING||old.events.any{it.key==key})
        val revised=if(value==null)old.followUps-key else old.followUps+(key to value)
        if(revised!=old.followUps)write(customer,old.copy(followUps=revised))
    }
    @Synchronized fun remove(customer:String){Files.deleteIfExists(file(customer).toPath())}
    private fun write(customer:String,data:TimelineView){
        require(data.events.size<=500&&data.followUps.size<=1000)
        check(directory.isDirectory||directory.mkdirs())
        val target=file(customer)
        val temp=File.createTempFile("timeline-",".part",directory)
        try{
            FileOutputStream(temp).use{raw->
                val out=DataOutputStream(raw.buffered())
                fun key(k:TimelineKey){out.writeUTF(k.source.name);out.writeUTF(k.sourceId)}
                out.writeInt(0x54585431);out.writeInt(data.events.size)
                for(event in data.events){key(event.key);out.writeLong(event.at);out.writeUTF(event.title);out.writeUTF(event.body)}
                out.writeInt(data.followUps.size)
                for((k,v) in data.followUps){key(k);out.writeUTF(v.note);out.writeBoolean(v.done)}
                out.flush();raw.fd.sync()
            }
            Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{temp.delete()}
    }
}
