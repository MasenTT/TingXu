package cn.tingxu.lab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException

internal class ShareProblem(message:String):IOException(message)

/**
 * Only a confirmed single-share copy enters this store. Stream bytes into a
 * staging directory, verify the audio, then atomically publish file + receipt.
 * The receipt can be replayed after process death without the sender's URI.
 */
internal class SharedRecordings(
    private val root:File,
    private val maxBytes:Long=512L*1024*1024,
    private val reserveBytes:Long=64L*1024*1024,
    private val space:()->Long={ root.usableSpace },
    private val prefix:String=PREFIX
){
    companion object {
        private const val PREFIX="tingxu-shared:"
        const val MIC_PREFIX="tingxu-mic:"
        private const val MAGIC=0x54585331
        private val hashPattern=Regex("[0-9a-f]{64}")
        private val scratch=Regex("[.](incoming|discard)-[0-9a-zA-Z-]+")
        internal fun digest(uri:String):String? =
            uri.takeIf{it.startsWith(PREFIX)||it.startsWith(MIC_PREFIX)}?.substringAfter(':')?.takeIf{hashPattern.matches(it)}
        internal fun id(uri:String):String =
            UUID.nameUUIDFromBytes((if(uri.startsWith(MIC_PREFIX))MIC_PREFIX else "")
                .plus(requireNotNull(digest(uri))).toByteArray(Charsets.UTF_8)).toString()
    }
    init {
        if(!root.isDirectory&&!root.mkdirs())throw ShareProblem("无法创建本机录音目录")
        root.listFiles()?.filter{scratch.matches(it.name)}?.forEach{it.deleteRecursively()}
    }
    fun local(uri:String):File?=uri.takeIf{it.startsWith(prefix)}?.let(::digest)?.let{File(File(root,it),"audio")}
    fun committed(uri:String):AudioFile?=uri.takeIf{it.startsWith(prefix)}?.let(::digest)?.let{receipt(File(root,it))}
    fun inventory():List<AudioFile> =
        root.listFiles().orEmpty().mapNotNull{if(hashPattern.matches(it.name))receipt(it)else null}

    private fun receipt(dir:File):AudioFile?=runCatching{
        val audio=File(dir,"audio")
        DataInputStream(File(dir,"receipt").inputStream().buffered()).use{d->
            check(d.readInt()==MAGIC)
            val name=d.readUTF()
            val bytes=d.readLong()
            val whenMs=d.readLong()
            check(d.read()==-1&&audio.isFile&&bytes>0&&bytes<=maxBytes&&audio.length()==bytes)
            AudioFile(prefix+dir.name,name,bytes,whenMs)
        }
    }.getOrNull()

    fun receive(name:String?,size:Long?,now:Long,open:()->InputStream,
                valid:(File)->Unit,continueCopy:()->Boolean={true}):AudioFile{
        if(size!=null&&size>maxBytes)throw ShareProblem("单次最多导入 512 MB 的录音")
        if(space()-reserveBytes<(size?.takeIf{it>0}?:1L))throw ShareProblem("手机存储空间不足，未导入录音")
        val stage=Files.createTempDirectory(root.toPath(),".incoming-").toFile()
        try {
            val audio=File(stage,"audio")
            val sha=MessageDigest.getInstance("SHA-256")
            var seen=0L
            var room=space()-reserveBytes
            var checkAt=8L*1024*1024
            fun notCanceled(){if(!continueCopy()||Thread.currentThread().isInterrupted)throw CancellationException()}
            notCanceled()
            FileOutputStream(audio).use{out->
                open().buffered().use {input->
                    val bytes=ByteArray(128*1024)
                    while(true){
                        notCanceled()
                        val n=input.read(bytes)
                        if(n<0)break
                        if(n==0)continue
                        if(seen+n>maxBytes)throw ShareProblem("单次最多导入 512 MB 的录音")
                        if(seen+n>room)throw ShareProblem("手机存储空间不足，未导入录音")
                        out.write(bytes,0,n);sha.update(bytes,0,n);seen+=n
                        if(seen>=checkAt){room=seen+space()-reserveBytes;checkAt=seen+8L*1024*1024}
                    }
                }
                out.fd.sync()
            }
            if(seen==0L)throw ShareProblem("分享的录音是空文件")
            if(size!=null&&size>0&&size!=seen)throw ShareProblem("录音大小与分享时不一致，请重新分享")
            val hash=sha.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            val target=File(root,hash)
            notCanceled()
            receipt(target)?.let{return it}
            if(target.exists())throw ShareProblem("已保存的副本无法读取，请删除旧导入后重新分享")
            valid(audio)
            val safeName=name?.substringAfterLast('/')?.substringAfterLast(92.toChar())?.filterNot{it.isISOControl()||it in "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"}?.trim()?.take(180)?.ifBlank{null}?:"分享录音"
            FileOutputStream(File(stage,"receipt")).use{out->
                val d=DataOutputStream(out.buffered())
                d.writeInt(MAGIC);d.writeUTF(safeName);d.writeLong(seen);d.writeLong(now)
                d.flush();out.fd.sync()
            }
            notCanceled()
            Files.move(stage.toPath(),target.toPath(),ATOMIC_MOVE)
            return AudioFile(prefix+hash,safeName,seen,now)
        }finally {stage.deleteRecursively()}
    }

    // Hide the ready receipt before removing an item, so recovery cannot
    // resurrect that copy if the process stops during deletion.
    fun discard(uri:String){
        val dir=local(uri)?.parentFile?:return
        if(!dir.exists())return
        val trash=File(root,".discard-"+UUID.randomUUID())
        Files.move(dir.toPath(),trash.toPath(),ATOMIC_MOVE)
        trash.deleteRecursively()
    }
}

