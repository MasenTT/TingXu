package cn.tingxu.lab
import android.content.Context
import android.net.Uri
import android.media.*
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class Native(val emit: (Int,String)->Boolean) {
    companion object {
        init {
            if(System.getProperty("java.vm.name")=="Dalvik")
                for(lib in listOf("c++_shared","onnxruntime","sherpa-onnx-c-api"))
                    System.loadLibrary(lib)
            System.loadLibrary("tingxu")
        }
    }
    fun progress(p:Int,label:String):Boolean = emit(p,label)
    external fun releaseIdleModel()
    external fun convert(a:String,b:String,rate:Int,ch:Int)
    external fun analyze(dir:String,pcm:String,ch:Int,people:Int,mode:Int):ByteArray
}
object Decode {
    fun unpack(ctx:Context,uri:Uri,temp:File,target:File,engine:Native):Int {
        val demux=MediaExtractor()
        try {
            demux.setDataSource(ctx,uri,null)
            val index=(0 until demux.trackCount).firstOrNull {
                demux.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            } ?: error("文件不包含音轨")
            demux.selectTrack(index)
            val fmt=demux.getTrackFormat(index)
            if(fmt.containsKey(MediaFormat.KEY_DURATION))
                require(fmt.getLong(MediaFormat.KEY_DURATION)<=3600000000L){"单次可处理 60 分钟以内的录音"}
            val mime=fmt.getString(MediaFormat.KEY_MIME)!!
            if(mime=="audio/raw") {
                val rate=fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val ch=fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(ch in 1..2 && (!fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                    fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT)){"请使用 16 位 PCM WAV"}
                FileOutputStream(temp).use { out->
                    val buf=java.nio.ByteBuffer.allocate(1024*1024)
                    while(true) {
                        buf.clear()
                        val n=demux.readSampleData(buf,0)
                        if(n<0)break
                        out.write(buf.array(),0,n)
                        if(Thread.interrupted())throw CancellationException()
                        require(out.channel.position()<=rate.toLong()*ch*7202){"超出时长上限"}
                        if(!demux.advance())break
                    }
                }
                return finish(temp,target,rate,ch,engine)
            }
            val codec=MediaCodec.createDecoderByType(mime)
            var ch=0;var hz=0
            try {
                codec.configure(fmt,null,null,0);codec.start()
                val info=MediaCodec.BufferInfo()
                var ended=false;var idle=0
                FileOutputStream(temp).use { out->
                    while(true){
                        if(Thread.interrupted())throw CancellationException()
                        if(!ended){
                            val i=codec.dequeueInputBuffer(10000)
                            if(i>=0){
                                val buf=codec.getInputBuffer(i)!!
                                buf.clear()
                                val size=demux.readSampleData(buf,0)
                                if(size<0){
                                    codec.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);ended=true
                                }else{
                                    codec.queueInputBuffer(i,0,size,demux.sampleTime,0);demux.advance()
                                }
                            }
                        }
                        val idx=codec.dequeueOutputBuffer(info,10000)
                        if(idx==MediaCodec.INFO_TRY_AGAIN_LATER){
                            check(++idle<1500){"解码超时"};continue
                        }
                        idle=0
                        if(idx<0)continue
                        try{
                            if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                                val f=codec.getOutputFormat(idx)
                                val count=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                val sr=f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                require(count in 1..2 && (ch==0 || ch==count&&hz==sr)){"声道或采样率不支持"}
                                ch=count;hz=sr
                                val pcm=codec.getOutputBuffer(idx)!!.apply {
                                    position(info.offset);limit(info.offset+info.size);order(ByteOrder.LITTLE_ENDIAN)
                                }
                                val encoding=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING) else 2
                                when(encoding){
                                    AudioFormat.ENCODING_PCM_16BIT -> while(pcm.hasRemaining())out.channel.write(pcm)
                                    AudioFormat.ENCODING_PCM_FLOAT ->{
                                        val converted=java.nio.ByteBuffer.allocate(info.size/2).order(ByteOrder.LITTLE_ENDIAN)
                                        while(pcm.remaining()>=4)converted.putShort((pcm.float.coerceIn(-1f,1f)*32767).toInt().toShort())
                                        out.write(converted.array())
                                    }
                                    else -> error("不支持的 PCM 编码")
                                }
                                require(out.channel.position()<=hz.toLong()*ch*7202){"录音超过 60 分钟"}
                            }
                        }finally{codec.releaseOutputBuffer(idx,false)}
                        if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
                    }
                }
            }finally{codec.release()}
            return finish(temp,target,hz,ch,engine)
        }finally{demux.release();temp.delete()}
    }
    private fun finish(src:File,out:File,hz:Int,ch:Int,native:Native):Int {
        require(src.length()>0 && hz in 8000..192000 && ch in 1..2){"无法读取音频"}
        if(hz==16000)check(src.renameTo(out)){"无法创建临时文件"}
        else native.convert(src.path,out.path,hz,ch)
        return ch
    }
}
