package cn.tingxu.lab

import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal class BackupProblem(message:String):IOException(message)
internal data class BackupAudio(val extension:String,val declaredBytes:Long?,val open:()->InputStream)
internal data class BackupInfo(val label:String,val source:String,val created:Long,val json:String,
    val audioSuffix:String?,val audioBytes:Long)

// Versioned, bounded, portable authenticated envelope. No name, source, text or audio
// metadata is in the public header. Each frame authenticates the header, ordinal and
// length; a separate final tag prevents accepting a truncated or extended archive.
internal object EncryptedBackup {
    private const val MAGIC=0x54584231 // TXB1
    private const val PAYLOAD=0x54585031 // TXP1
    private const val ITERATIONS=600000
    private const val CHUNK=256*1024
    const val MAX_AUDIO=256L*1024*1024
    private const val MAX_DOC=16*1024*1024
    private const val MAX_PLAIN=MAX_AUDIO+MAX_DOC+32768
    private const val MAX_ARCHIVE=MAX_PLAIN+MAX_PLAIN/CHUNK*20+256
    private const val HEAD=32
    private const val TAG=16
    private val rng=SecureRandom()
    private val suffixes=setOf("m4a","wav","mp3","aac","amr","caf","flac","opus","ogg","3gp","3gpp","mp4","m4b","mka","oga","aif","aiff","awb","audio")

    fun validPassword(pass:CharArray)=pass.size in 12..256&&pass.toSet().size>=4
    fun suffix(name:String)=name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT).takeIf{it in suffixes}?:"audio"
    private fun clean(label:String)=label.filterNot{it.isISOControl()}.take(240)
    private fun key(pass:CharArray,head:ByteArray):SecretKeySpec{
        if(pass.isEmpty()||pass.size>256)throw BackupProblem("密码不符合备份格式")
        val spec=PBEKeySpec(pass,head.copyOfRange(8,24),ITERATIONS,256)
        try{
            val raw=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try{return SecretKeySpec(raw,"AES")}finally{raw.fill(0)}
        }finally{spec.clearPassword()}
    }
    private fun cipher(mode:Int,key:SecretKeySpec,head:ByteArray,index:Int,size:Int):Cipher{
        val iv=ByteBuffer.allocate(12).put(head,24,8).putInt(index).array()
        val aad=ByteBuffer.allocate(HEAD+8).put(head).putInt(index).putInt(size).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply{
            init(mode,key,GCMParameterSpec(128,iv));updateAAD(aad)
        }
    }
    private fun ensureActive(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("备份操作已停止")
    }

    fun write(output:OutputStream,pass:CharArray,label:String,source:String,created:Long,json:String,audio:BackupAudio?=null){
        if(!validPassword(pass))throw BackupProblem("请填写至少 12 个字符的独立备份密码")
        if(created<0)throw BackupProblem("录音时间无效")
        val doc=json.toByteArray(Charsets.UTF_8)
        if(doc.isEmpty()||doc.size>MAX_DOC)throw BackupProblem("转写稿为空或超过 16 MiB")
        if((audio?.declaredBytes?:0L)>MAX_AUDIO)throw BackupProblem("原音超过 256 MiB，可只备份文稿")
        val head=ByteBuffer.allocate(HEAD).putInt(MAGIC).putInt(ITERATIONS)
            .put(ByteArray(24).also(rng::nextBytes)).array()
        val key=key(pass,head)
        val header=ByteArrayOutputStream()
        DataOutputStream(header).use{
            it.writeInt(PAYLOAD)
            it.writeUTF(clean(label))
            it.writeUTF(clean(source))
            it.writeLong(created)
            it.writeBoolean(audio!=null)
            if(audio!=null)it.writeUTF(suffix("."+audio.extension))
            it.writeInt(doc.size);it.write(doc)
        }
        doc.fill(0)
        val prefix=header.toByteArray()
        header.reset()
        val stream=try{
            SequenceInputStream(ByteArrayInputStream(prefix),if(audio==null)ByteArrayInputStream(ByteArray(0))
                else CheckedAudio(audio.open(),audio.declaredBytes))
        }catch(e:Exception){prefix.fill(0);throw e}
        val buf=ByteArray(CHUNK)
        val out=DataOutputStream(output)
        var total=0L
        var index=0
        try{
            // App only persists the encrypted result. No intermediate cleartext file.
            stream.use{input->
                out.write(head)
                while(true){
                    ensureActive()
                    val n=readFrame(input,buf)
                    total+=n
                    if(total>MAX_PLAIN)throw BackupProblem("备份超过大小上限")
                    out.writeInt(n);out.write(cipher(Cipher.ENCRYPT_MODE,key,head,index,n).doFinal(buf,0,n))
                    if(n==0)break
                    index++
                }
                out.flush()
            }
        }finally{buf.fill(0);prefix.fill(0)}
    }

    // Limited sized frame, with each index fixed by the stream order.
    private fun readFrame(input:InputStream,buf:ByteArray):Int{
        var count=0
        while(count<buf.size){
            val n=input.read(buf,count,buf.size-count)
            if(n<0)break
            if(n==0){
                val one=input.read()
                if(one<0)break
                buf[count++]=one.toByte()
            }else count+=n
        }
        return count
    }

    private class CheckedAudio(input:InputStream,private val expected:Long?):FilterInputStream(input){
        private var count=0L
        private fun checkCount(result:Int){
            if(result>0)count+=result
            if(count>MAX_AUDIO)throw BackupProblem("原音超过 256 MiB，可只备份文稿")
            if(result<0&&(count==0L||expected!=null&&expected>0&&count!=expected))
                throw BackupProblem("原音为空或读取不完整，未生成备份")
        }
        override fun read():Int=inherited().read().also{checkCount(if(it==-1)-1 else 1)}
        override fun read(b:ByteArray,offset:Int,n:Int):Int=inherited().read(b,offset,n).also(::checkCount)
        private fun inherited()=`in`
    }

    // audioOut, when supplied, must be a private disposable file. Bytes are
    // individually authenticated but must not be exposed until verify returns.
    fun verify(input:InputStream,pass:CharArray,audioOut:OutputStream?=null):BackupInfo {
        try{
            DataInputStream(Decrypting(input,pass)).use{d->
                if(d.readInt()!=PAYLOAD)throw BackupProblem("备份内容格式不受支持")
                val title=d.readUTF()
                val origin=d.readUTF()
                val whenMs=d.readLong()
                if(title.length>240||origin.length>240||whenMs<0)throw BackupProblem("备份的来源信息损坏")
                val suffix=if(d.readBoolean())d.readUTF() else null
                if(suffix!=null&&suffix !in suffixes)throw BackupProblem("备份的录音格式不受支持")
                val size=d.readInt()
                if(size !in 1..MAX_DOC)throw BackupProblem("备份的转写稿长度不受支持")
                val doc=ByteArray(size)
                val json=try{d.readFully(doc);doc.toString(Charsets.UTF_8)}finally{doc.fill(0)}
                var audioBytes=0L
                if(suffix==null){
                    if(d.read()!=-1)throw BackupProblem("备份包含未登记的内容")
                }else{
                    val block=ByteArray(65536)
                    try{
                        while(true){
                            ensureActive()
                            val n=d.read(block)
                            if(n<0)break
                            audioBytes+=n
                            if(audioBytes>MAX_AUDIO)throw BackupProblem("备份中的原音过大")
                            audioOut?.write(block,0,n)
                        }
                        if(audioBytes==0L)throw BackupProblem("备份中的原音为空")
                    }finally{block.fill(0)}
                }
                return BackupInfo(title,origin,whenMs,json,suffix,audioBytes)
            }
        }catch(_:AEADBadTagException){throw BackupProblem("密码不正确，或备份文件已损坏")}
        catch(_:EOFException){throw BackupProblem("备份文件不完整，无法验证")}
    }

    private class Decrypting(input:InputStream,pass:CharArray):InputStream(){
        private val raw=DataInputStream(input.buffered())
        private val head=ByteArray(HEAD)
        private val secret:SecretKeySpec
        private var frame=ByteArray(0)
        private var pos=0
        private var index=0
        private var end=false
        private var closed=false
        private var total=0L
        init{
            try{
                raw.readFully(head)
                val flag=ByteBuffer.wrap(head)
                if(flag.int!=MAGIC||flag.int!=ITERATIONS)throw BackupProblem("不是支持的听叙加密备份")
                secret=key(pass,head)
            }catch(e:Exception){raw.close();throw e}
        }
        private fun availableFrame():Boolean {
            ensureActive()
            if(closed)throw IOException("读取已结束")
            if(end)return false
            if(pos<frame.size)return true
            frame.fill(0)
            val len=raw.readInt()
            if(len !in 0..CHUNK||total+len>MAX_PLAIN)throw BackupProblem("加密备份数据长度无效")
            val enc=ByteArray(len+TAG)
            raw.readFully(enc)
            frame=cipher(Cipher.DECRYPT_MODE,secret,head,index,len).doFinal(enc)
            check(frame.size==len)
            pos=0
            total+=len
            index++
            if(len==0){
                end=true
                if(raw.read()!=-1)throw BackupProblem("备份尾部有多余数据")
                return false
            }
            return true
        }
        override fun read():Int=if(!availableFrame())-1 else frame[pos++].toInt() and 255
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            if(!availableFrame())return -1
            val n=minOf(len,frame.size-pos)
            System.arraycopy(frame,pos,b,off,n);pos+=n;return n
        }
        override fun close(){closed=true;frame.fill(0);raw.close()}
    }

    data class Receipt(val bytes:Long,val sha256:ByteArray)
    fun receipt(input:InputStream):Receipt {
        val checksum=MessageDigest.getInstance("SHA-256")
        var bytes=0L
        val buf=ByteArray(131072)
        input.use{opened->
            while(true){
                ensureActive()
                val n=opened.read(buf)
                if(n<0)break
                if(n==0){
                    val one=opened.read()
                    if(one<0)break
                    bytes++;if(bytes>MAX_ARCHIVE)throw BackupProblem("写入回读超出备份大小")
                    checksum.update(one.toByte())
                }else{
                    bytes+=n
                    if(bytes>MAX_ARCHIVE)throw BackupProblem("写入回读超出备份大小")
                    checksum.update(buf,0,n)
                }
            }
        }
        return Receipt(bytes,checksum.digest())
    }

    // The adapter receives ciphertext only. An OS write grant or a future
    // authorised provider transport can implement it without learning the password.
    interface Destination{
        fun openForWrite():OutputStream
        fun openForVerification():InputStream
    }

    fun deliver(staged:File,expected:Receipt,destination:Destination):Receipt{
        val have=receipt(staged.inputStream())
        if(have.bytes!=expected.bytes||!MessageDigest.isEqual(have.sha256,expected.sha256))
            throw BackupProblem("准备好的加密备份已变化，未写入")
        try{
            destination.openForWrite().use{out->
                staged.inputStream().use{input->
                    val buf=ByteArray(131072)
                    var sent=0L
                    while(true){
                        ensureActive()
                        val n=input.read(buf)
                        if(n<0)break
                        sent+=n
                        if(sent>expected.bytes)throw BackupProblem("待保存的备份长度变化")
                        out.write(buf,0,n)
                    }
                    if(sent!=expected.bytes)throw BackupProblem("待保存的备份不完整")
                    out.flush()
                }
            }
        }catch(_:Exception){throw BackupProblem("保存未完成；所选位置可能有不完整副本")}
        val got=try{receipt(destination.openForVerification())}
        catch(_:Exception){throw BackupProblem("写入后无法回读校验，未确认保存成功")}
        if(got.bytes!=expected.bytes||!MessageDigest.isEqual(got.sha256,expected.sha256))
            throw BackupProblem("回读校验不一致，未确认保存成功")
        return got
    }
}

