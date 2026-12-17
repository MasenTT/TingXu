package cn.tingxu.lab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

// Only fixed status phrases are stored alongside the existing catalog note.
// The on-disk catalog schema remains readable by 0.5.6.
internal enum class RecoveryMark(val label:String){
    NONE(""),REOPEN("重开后发现待转写录音"),CONTINUE("重开后继续未完成任务"),RESULT("恢复已保存稿件");
    fun note(reason:String="")=listOf(label,reason).filter{it.isNotBlank()}.distinct().joinToString(" · ")
    companion object{
        fun from(note:String)=values().firstOrNull{it!=NONE&&note.substringBefore(" · ")==it.label}?:NONE
    }
}

internal enum class ExecutionMode(val title:String){
    FRONT("前台"),CONTINUOUS("持续"),PERIODIC("定期"),INACTIVE("已离开")
}
internal data class ExecutionPoint(
    val mode:ExecutionMode,val dark:Boolean,val keyguard:Boolean,val revision:Long,val stable:Boolean=true
){
    val isLocked get()=dark&&keyguard
    val trace get()=mode.title+(if(dark)"息屏" else "亮屏")+" 锁屏="+isLocked
}
// Scan less frequently while the screen is off and no recording is still
// settling. Foreground, scheduled delivery and explicit scans are unchanged.
internal fun automaticScanSpacing(mode:ExecutionMode,dark:Boolean,awaitingStability:Boolean)=
    if(mode==ExecutionMode.CONTINUOUS&&dark&&!awaitingStability)18000L else 6000L

internal enum class CompletionKind{
    LOCKED_CONTINUOUS,LOCKED_PERIODIC,REOPENED,RECOVERED_BACKGROUND,SCREEN_UNVERIFIED,NORMAL
}
internal fun completionKind(recovery:RecoveryMark,began:ExecutionPoint?,analyzed:ExecutionPoint?,committed:ExecutionPoint,discovered:ExecutionPoint?):CompletionKind{
    if(recovery!=RecoveryMark.NONE)return if(committed.mode==ExecutionMode.FRONT)CompletionKind.REOPENED else CompletionKind.RECOVERED_BACKGROUND
    if(began!=null&&began==discovered&&began==analyzed&&began==committed&&began.isLocked&&began.stable)return when(began.mode){
        ExecutionMode.CONTINUOUS->CompletionKind.LOCKED_CONTINUOUS
        ExecutionMode.PERIODIC->CompletionKind.LOCKED_PERIODIC
        else->CompletionKind.SCREEN_UNVERIFIED
    }
    return if(discovered?.dark==true||began?.dark==true||analyzed?.dark==true||committed.dark)CompletionKind.SCREEN_UNVERIFIED else CompletionKind.NORMAL
}

private val qaTraceName=Regex("""^tx051-([ab]-[0-9]{10,13})[.]wav$""")
private val safeTraceToken=Regex("""(?:[ab]-[0-9]{10,13}|[0-9a-f]{8}|unknown)""")
internal fun evidenceToken(filename:String,id:String)=qaTraceName.matchEntire(filename)?.groupValues?.get(1)
    ?:id.take(8).takeIf{safeTraceToken.matches(it)}?:"unknown"
internal data class TimedPoint(val at:Long,val sample:ExecutionPoint)
internal data class EvidenceTrace(
    val token:String,val seenAt:Long,val seen:ExecutionPoint?,val beganAt:Long,val began:ExecutionPoint?,
    val analyzedAt:Long,val analyzed:ExecutionPoint?,val savedAt:Long,val saved:ExecutionPoint,
    val result:CompletionKind
){
    fun line():String{
        require(safeTraceToken.matches(token))
        fun format(name:String,at:Long,point:ExecutionPoint?):String{
            if(point==null||at<=0)return name+"未知"
            return name+"@"+at+" "+point.trace+" W"+point.revision+if(point.stable)"" else "?"
        }
        val label=when(result){
            CompletionKind.LOCKED_CONTINUOUS->"持续模式锁屏完成"
            CompletionKind.LOCKED_PERIODIC->"定期模式锁屏完成"
            CompletionKind.REOPENED->"重开或回前台补转"
            CompletionKind.RECOVERED_BACKGROUND->"恢复中断任务"
            CompletionKind.SCREEN_UNVERIFIED->"完成；未证实全程锁屏"
            CompletionKind.NORMAL->"完成"
        }
        return listOf("样本="+token,label,format("发现",seenAt,seen),format("开始",beganAt,began),
            format("识别",analyzedAt,analyzed),format("保存",savedAt,saved)).joinToString(" · ")
    }
}

internal data class SessionLease(val id:String,val process:String,val pid:Int,val started:Long,val until:Long)
internal data class SessionInterruption(val detected:Long,val reason:String)
internal data class SessionSnapshot(val active:SessionLease?=null,val interruption:SessionInterruption?=null)

internal class SessionCheckpoint(private val file:File){
    @Volatile var state=load()
        private set

    private fun load():SessionSnapshot {
        if(!file.isFile)return SessionSnapshot()
        return runCatching{
            DataInputStream(file.inputStream().buffered()).use{d->
                check(d.readInt()==0x54584231)
                val active=if(d.readBoolean())SessionLease(d.readUTF(),d.readUTF(),d.readInt(),d.readLong(),d.readLong())else null
                val interruption=if(d.readBoolean())SessionInterruption(d.readLong(),d.readUTF())else null
                check(d.read()==-1)
                SessionSnapshot(active,interruption)
            }
        }.getOrElse{SessionSnapshot(interruption=SessionInterruption(file.lastModified().takeIf{it>0}?:1L,"旧检查点无法读取，未自动恢复持续扫描"))}
    }
    private fun save(next:SessionSnapshot){
        val temp=File(file.parentFile,file.name+".part")
        try{
            FileOutputStream(temp).use{out->
                val d=DataOutputStream(out.buffered())
                d.writeInt(0x54584231)
                val active=next.active
                d.writeBoolean(active!=null)
                if(active!=null){
                    check(active.until>active.started)
                    d.writeUTF(active.id);d.writeUTF(active.process);d.writeInt(active.pid)
                    d.writeLong(active.started);d.writeLong(active.until)
                }
                val interrupted=next.interruption
                d.writeBoolean(interrupted!=null)
                if(interrupted!=null){d.writeLong(interrupted.detected);d.writeUTF(interrupted.reason)}
                d.flush();out.fd.sync()
            }
            Files.move(temp.toPath(),file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
            state=next
        }finally{temp.delete()}
    }
    @Synchronized fun begin(lease:SessionLease){
        check(state.active==null){"上一持续会话未结束"}
        save(SessionSnapshot(active=lease))
    }
    @Synchronized fun finish(id:String):Boolean{
        if(state.active?.id!=id)return false
        save(state.copy(active=null))
        return true
    }
    @Synchronized fun recover(process:String,now:Long,reason:(SessionLease)->String):SessionInterruption?{
        val previous=state.active?:return null
        if(previous.process==process)return null
        val interruption=SessionInterruption(now,reason(previous))
        save(SessionSnapshot(interruption=interruption))
        return interruption
    }
    @Synchronized fun migrateInterruption(now:Long,reason:String):SessionInterruption?{
        if(state.active!=null||state.interruption!=null)return null
        val interruption=SessionInterruption(now,reason)
        save(SessionSnapshot(interruption=interruption))
        return interruption
    }
}

