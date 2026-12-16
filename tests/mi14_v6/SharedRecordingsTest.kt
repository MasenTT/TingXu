package cn.tingxu.lab

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CancellationException

object SharedRecordingsTest {
    @JvmStatic fun main(args:Array<String>){
        val tmp=Files.createTempDirectory("tx-share-test").toFile()
        try{run(tmp)}finally{tmp.deleteRecursively()}
    }
    private fun wav(samples:Int):ByteArray{
        val buf=ByteBuffer.allocate(44+2*samples).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36+2*samples).put("WAVEfmt ".toByteArray())
        buf.putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
        buf.put("data".toByteArray()).putInt(2*samples)
        repeat(samples){buf.putShort((it%200-100).toShort())}
        return buf.array()
    }
    private fun run(root:File){
        val storeDir=File(root,"private")
        val catalogDir=File(root,"catalog")
        val sample=wav(3840)
        val another=wav(3900)
        var store=SharedRecordings(storeDir)
        val baseline=Folder("sample-share","sample",true,true)
        var db=Catalog(catalogDir)
        db.configure(Origin.PHONE,baseline)
        val old=AudioFile("local/previous","old.wav",10L,1000)
        db.observe(Origin.PHONE,listOf(old),1000)
        fun source()=ByteArrayInputStream(sample)
        fun gotAudio(f:File){check(f.inputStream().use{it.readNBytes(4).decodeToString()}=="RIFF")}
        val first=store.receive("parent\\folder/one.wav",sample.size.toLong(),1000,::source,::gotAudio)
        val path=checkNotNull(store.local(first.uri))
        check(first.name=="one.wav"&&first.size==sample.size.toLong()&&path.readBytes().contentEquals(sample))
        check(store.local("file:///etc/passwd")==null&&store.local("tingxu-shared:../../secret")==null)
        val receipt=checkNotNull(store.committed(first.uri))
        check(receipt==first&&store.inventory()==listOf(first))
        check(!File(path.parentFile,"receipt").readBytes().decodeToString().contains("parent"))
        println("PASS verified local WAV copy, filename normalization, no source path or foreign URI")
        // Interrupted before copying all bytes: staged directory is invisible and removed on restart.
        File(storeDir,".incoming-test").apply{mkdir();File(this,"audio").writeBytes(another)}
        File(storeDir,".discard-test").apply{mkdir();File(this,"audio").writeBytes(another)}
        store=SharedRecordings(storeDir)
        check(storeDir.listFiles()!!.single()==path.parentFile)
        // Interrupted after the atomic receipt but before writing any task.
        db=Catalog(catalogDir);check(db.snapshot().items.single().stage==Stage.HISTORY)
        repeat(3){db.acceptShared(store.inventory(),reconcile=true)}
        val task=db.snapshot().items.single{it.shared}
        check(task.sourceLabel=="分享导入"&&task.origin==Origin.RECORDER&&task.standalone&&!task.manual)
        check(db.snapshot().folders.keys==setOf(Origin.PHONE))
        check(db.snapshot().items.single{!it.shared}.stage==Stage.HISTORY)
        check(db.claim(setOf(Origin.PHONE),allowManual=false)==null)
        val claimed=checkNotNull(db.claim(emptySet(),allowManual=false,allowShared=true))
        check(claimed.id==task.id&&db.claim(emptySet(),allowShared=true)==null)
        println("PASS recovery of persisted share, one foreground job without enabling recording directories or historical batches")
        // Interrupted in recognition, then complete from the persisted file and retain edits.
        db=Catalog(catalogDir);db.acceptShared(store.inventory(),reconcile=true)
        check(db.claim(emptySet(),allowShared=true)?.id==task.id)
        db.finish(task.id,"original");db.edit(task.id,"user revision")
        val repeated=store.receive("same-audio-other-name.wav",null,2000,::source,{error("duplicate must not be decoded")})
        check(repeated==first)
        db=Catalog(catalogDir);db.acceptShared(store.inventory(),reconcile=true)
        check(db.read(task.id)=="user revision"&&db.read(task.id,true)=="original")
        check(db.snapshot().items.count{it.shared}==1&&db.claim(emptySet(),allowShared=true)==null)
        println("PASS interruption, retry and repeated URI contents deduplicate; completed original and edits preserved")
        val second=store.receive("one.wav",another.size.toLong(),3000,{ByteArrayInputStream(another)},::gotAudio)
        check(second.uri!=first.uri)
        db.acceptShared(listOf(second))
        val other=db.snapshot().items.single{it.file==second}
        check(db.claim(emptySet(),now=4000,allowShared=true)?.id==other.id)
        db.defer(other.id,true,4000,"temporary")
        check(db.claim(emptySet(),now=33999,allowShared=true)==null)
        check(db.claim(emptySet(),now=34000,allowShared=true)?.id==other.id)
        db.finish(other.id,null,"local decode failed")
        db.request(setOf(other.id),35000)
        val retries=checkNotNull(db.claim(emptySet(),now=35001,allowShared=true))
        check(retries.id==other.id)
        db.finish(other.id,null,cancel=true)
        check(db.snapshot().items.single{it.id==other.id}.stage==Stage.SKIPPED)
        println("PASS identical names with different audio stay distinct; bounded reattempt and cancel respect same identity")
        // One failed or denied copy must not leave any receipt or new task behind.
        val before=store.inventory().sortedBy{it.uri}
        fun failed(action:()->Unit){
            check(runCatching(action).isFailure)
            check(store.inventory().sortedBy{it.uri}==before&&storeDir.listFiles()!!.none{it.name.startsWith(".")})
        }
        failed{store.receive("no.wav",null,36000,{throw SecurityException("grant expired")},::gotAudio)}
        val denied=object:InputStream(){
            var count=0
            override fun read():Int=throw UnsupportedOperationException()
            override fun read(bytes:ByteArray,offset:Int,length:Int):Int{
                if(count++>0)throw SecurityException("grant closed mid-copy")
                val n=minOf(1000,length);sample.copyInto(bytes,offset,0,n);return n
            }
        }
        failed{store.receive("no.wav",null,36000,{denied},::gotAudio)}
        failed{store.receive("truncated.wav",10000,36000,::source,::gotAudio)}
        failed{store.receive("empty.wav",0,36000,{ByteArrayInputStream(byteArrayOf())},::gotAudio)}
        failed{store.receive("bad.wav",null,36000,{ByteArrayInputStream("not audio".toByteArray())},::gotAudio)}
        var iterations=0
        val cancel=runCatching{store.receive("cancel.wav",null,36000,::source,::gotAudio){++iterations<3}}
        check(cancel.exceptionOrNull() is CancellationException)
        check(store.inventory().sortedBy{it.uri}==before&&storeDir.listFiles()!!.none{it.name.startsWith(".")})
        println("PASS access loss before or during copy, canceled copy, empty, invalid and truncated leave no visible recording")
        val smallDir=File(root,"tiny")
        val small=SharedRecordings(smallDir,maxBytes=4096)
        var opened=false
        check(runCatching{small.receive("large.wav",sample.size.toLong(),37000,{opened=true;source()},::gotAudio)}.isFailure&&!opened)
        check(runCatching{small.receive("large.wav",null,37000,::source,::gotAudio)}.isFailure)
        check(small.inventory().isEmpty()&&smallDir.listFiles()!!.isEmpty())
        val filled=SharedRecordings(File(root,"filled"),space={64L*1024*1024})
        check(runCatching{filled.receive("full.wav",null,37000,{opened=true;source()},::gotAudio)}.isFailure&&!opened)
        println("PASS per-file size cap, bounded streaming for unknown size, free-space reserve")
        // Delete only the app copy. A crash before catalog removal retains readable text but cannot requeue the copy.
        store.discard(first.uri)
        check(!path.exists()&&store.inventory().single()==second)
        db=Catalog(catalogDir);db.acceptShared(store.inventory(),reconcile=true)
        val changed=db.snapshot().items.single{it.id==task.id}
        check(!changed.present&&changed.stage==Stage.DONE&&db.read(task.id)=="user revision")
        check(db.claim(emptySet(),allowShared=true)==null)
        db.remove(task.id)
        store.discard(second.uri);db.remove(other.id)
        check(db.snapshot().items.none{it.shared}&&store.inventory().isEmpty())
        val explicitlyResent=store.receive("one.wav",null,38000,::source,::gotAudio)
        db.acceptShared(listOf(explicitlyResent));db.acceptShared(listOf(explicitlyResent))
        check(db.snapshot().items.count{it.shared}==1&&db.claim(emptySet(),allowShared=true)?.id==task.id)
        println("PASS remove copy without resurrecting; a deliberate re-share starts exactly one job")
    }
}

