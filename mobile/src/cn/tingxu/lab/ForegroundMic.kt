package cn.tingxu.lab

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

// Owned by the Activity; no service, receiver or automatic permission continuation.
internal class ForegroundMic(private val context:Context){
    companion object {
        private val cleaned=java.util.concurrent.atomic.AtomicBoolean()
    }
    init{
        if(cleaned.compareAndSet(false,true)){
            context.cacheDir.listFiles()?.filter{it.isFile&&it.name.startsWith("mic-pending-")&&it.extension=="m4a"}?.forEach{it.delete()}
        }
    }
    private var recorder:MediaRecorder?=null
    private var stage:File?=null
    val active get()=recorder!=null

    @Suppress("DEPRECATION")
    fun start(atLimit:()->Unit,onError:()->Unit){
        check(!active)
        require(context.cacheDir.usableSpace>=128L*1024*1024){"存储空间不足，无法开始录音"}
        val temp=File.createTempFile("mic-pending-", ".m4a",context.cacheDir)
        var candidate:MediaRecorder?=null
        try{
            val m=if(Build.VERSION.SDK_INT>=31)MediaRecorder(context) else MediaRecorder()
            candidate=m
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioChannels(1)
            m.setAudioSamplingRate(44100)
            m.setAudioEncodingBitRate(64000)
            m.setMaxDuration(60*60*1000)
            m.setMaxFileSize(minOf(40L*1024*1024, (context.cacheDir.usableSpace-64L*1024*1024)/2))
            m.setOutputFile(temp.path)
            m.setOnInfoListener{which,what,_->if(which===recorder&&(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED||what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED))atLimit()}
            m.setOnErrorListener{which,_,_->if(which===recorder){stop(false);onError()}}
            m.prepare()
            m.start()
            stage=temp
            recorder=m
        }catch(e:Exception){
            runCatching{candidate?.release()}
            temp.delete()
            throw IllegalStateException("无法开启麦克风，请检查权限或其他录音应用",e)
        }
    }
    fun stop(save:Boolean,atLimit:Boolean=false):File?{
        val m=recorder?:return null
        val temp=stage
        recorder=null;stage=null
        val ended=runCatching{m.stop()}.isSuccess
        runCatching{m.release()}
        // The platform may have finalized the file at its own limit.
        // Ingestion still validates that it is a playable audio container.
        if(save&&(ended||atLimit)&&temp!=null&&temp.length()>0)return temp
        temp?.delete()
        return null
    }
}
