package cn.tingxu.lab

import java.nio.file.Files
import java.util.concurrent.*
object Scale {
 @JvmStatic fun main(args:Array<String>){
    val folder=Files.createTempDirectory("tx-scale").toFile()
    fun mark()=System.nanoTime()/1000000
    try{
        var db=Catalog(folder)
        val o=Origin.RECORDER
        db.configure(o,Folder("dir","record",true,true))
        val audio=(0 until 25000).map{AudioFile("local/$it","录音-$it.wav",33720,10000L+it)}
        val a=mark()
        db.observe(o,audio,100000)
        val b=mark()
        db=Catalog(folder)
        val c=mark()
        db.observe(o,audio,106000)
        val d=mark()
        check(db.snapshot().items.size==25000)
        check(db.snapshot().items.all{it.stage==Stage.HISTORY})
        val extra=audio+AudioFile("local/new","new.wav",23040,10)
        db.observe(o,extra,112000);db.observe(o,extra,118000)
        val job=checkNotNull(db.claim(setOf(o)))
        check(job.file.name=="new.wav")
        db.finish(job.id,"original")
        db.edit(job.id,"draft")
        val other=db.saveSingle(AudioFile("local/other","other.wav",1000,0),"other")
        val published=db.snapshot()
        val writer=Executors.newSingleThreadScheduledExecutor()
        val reader=Executors.newSingleThreadExecutor()
        val release=CountDownLatch(1)
        try{
            val lane=SavedDocumentLane(writer,reader)
            val blocked=CountDownLatch(1)
            writer.execute{blocked.countDown();release.await(10,TimeUnit.SECONDS)}
            check(blocked.await(3,TimeUnit.SECONDS))
            val oldPath=writer.submit<String>{db.read(job.id)}
            val start=System.nanoTime()
            val read=CompletableFuture<String>()
            lane.read(job.id){read.complete(db.readPublished(published,job.id))}
            check(read.get(3,TimeUnit.SECONDS)=="draft"&&!oldPath.isDone)
            val micros=(System.nanoTime()-start)/1000
            val original=CompletableFuture<String>()
            lane.read(job.id){original.complete(db.readPublished(published,job.id,true))}
            check(original.get(3,TimeUnit.SECONDS)=="original")
            check(runCatching{db.readPublished(published,published.items.first().id)}.isFailure)
            check(runCatching{db.readPublished(published,"../bad")}.isFailure)
            lane.change(job.id){db.edit(job.id,"draft2")}
            lane.change(job.id){db.edit(job.id,"draft3")}
            val after=CompletableFuture<String>()
            lane.read(job.id){after.complete(db.readPublished(published,job.id))}
            val unrelated=CompletableFuture<String>()
            lane.read(other){unrelated.complete(db.readPublished(published,other))}
            check(unrelated.get(3,TimeUnit.SECONDS)=="other"&&!after.isDone&&!oldPath.isDone)
            release.countDown()
            check(oldPath.get(3,TimeUnit.SECONDS)=="draft")
            check(after.get(3,TimeUnit.SECONDS)=="draft3")
            val deleted=CompletableFuture<Boolean>()
            lane.change(job.id){db.remove(job.id)}
            lane.read(job.id){deleted.complete(runCatching{db.readPublished(published,job.id)}.isFailure)}
            check(deleted.get(3,TimeUnit.SECONDS))
            println("PASS 25000-row saved read while scan blocked (JVM "+micros+" us, file only), draft, original, pending edits, removal, ID checks")
        }finally{release.countDown();writer.shutdownNow();reader.shutdownNow()}
        // A stalled SAF listing must leave the catalog writer available for a
        // confirmed, already-persisted share and its actual worker dispatch.
        val serial=Executors.newSingleThreadExecutor()
        val scanner=Executors.newSingleThreadExecutor()
        val engine=Executors.newSingleThreadExecutor()
        val scanRelease=CountDownLatch(1)
        val engineRelease=CountDownLatch(1)
        try{
            val started=CountDownLatch(1)
            val received=CompletableFuture<FolderScan>()
            val lane=DirectoryReadLane(scanner,serial)
            check(serial.submit<Boolean>{
                lane.start({
                    started.countDown();check(scanRelease.await(10,TimeUnit.SECONDS))
                    FolderScan(audio,0,0)
                }){received.complete(it.getOrThrow())}
            }.get(2,TimeUnit.SECONDS))
            check(started.await(2,TimeUnit.SECONDS))
            val token=SharedRecordings(folder.resolve("synthetic-shares")).receive("share.wav",null,1,
                {"synthetic fixture".byteInputStream()},{})
            val dispatched=CompletableFuture<String>()
            val begin=System.nanoTime()
            serial.execute{
                check(lane.running)
                check(!lane.start({error("duplicate scan was not coalesced")}){})
                db.acceptShared(listOf(token))
                val claimed=checkNotNull(db.claim(emptySet(),allowManual=false,allowShared=true))
                check(claimed.shared&&db.claim(emptySet(),allowShared=true)==null)
                engine.execute{dispatched.complete(claimed.id);engineRelease.await(5,TimeUnit.SECONDS)}
            }
            check(dispatched.get(2,TimeUnit.SECONDS)==SharedRecordings.id(token.uri)&&!received.isDone)
            val took=(System.nanoTime()-begin)/1000
            engineRelease.countDown()
            scanRelease.countDown()
            check(received.get(2,TimeUnit.SECONDS).files.size==25000)
            val failed=CompletableFuture<Boolean>()
            check(serial.submit<Boolean>{
                lane.start({error("synthetic provider failure")}){failed.complete(it.isFailure&&!lane.running)}
            }.get(2,TimeUnit.SECONDS))
            check(failed.get(2,TimeUnit.SECONDS))
            println("PASS 25000-row directory read blocked; share committed, claimed and dispatched on a test worker in "+took+" us before release")
            println("PASS directory read requests coalesced; worker exception safely clears in-flight state")
        }finally{scanRelease.countDown();engineRelease.countDown();serial.shutdownNow();scanner.shutdownNow();engine.shutdownNow()}
        println("PASS 25000 history + 1 new. Inventory ms="+(b-a)+", reopen ms="+(c-b)+", unchanged rescan ms="+(d-c))
    }finally{folder.deleteRecursively()}
 }
}
