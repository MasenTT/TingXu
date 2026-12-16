package cn.tingxu.lab

import java.nio.file.Files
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
        println("PASS 25000 history + 1 new. Inventory ms="+(b-a)+", reopen ms="+(c-b)+", unchanged rescan ms="+(d-c))
    }finally{folder.deleteRecursively()}
 }
}
