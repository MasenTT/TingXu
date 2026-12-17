package cn.tingxu.lab

import java.nio.file.Files

object ForegroundMicReceiptTest {
    @JvmStatic fun main(args:Array<String>){
        val dir=Files.createTempDirectory("tx-mic-test").toFile()
        try{
            val store=SharedRecordings(dir.resolve("mic"),prefix=SharedRecordings.MIC_PREFIX)
            val shares=SharedRecordings(dir.resolve("shares"))
            val payload=ByteArray(2048){(it%91).toByte()}
            fun storeIn(s:SharedRecordings)=s.receive("样本.m4a",payload.size.toLong(),1,{payload.inputStream()},{check(it.readBytes().contentEquals(payload))})
            val captured=storeIn(store)
            val imported=storeIn(shares)
            check(storeIn(store).uri==captured.uri)
            check(SharedRecordings.id(captured.uri)!=SharedRecordings.id(imported.uri))
            check(shares.local(captured.uri)==null&&store.local(imported.uri)==null)
            val root=dir.resolve("catalog")
            var db=Catalog(root)
            db.acceptShared(store.inventory()+shares.inventory(),reconcile=true)
            val job=checkNotNull(db.claim(emptySet(),allowShared=true))
            check(job.sourceLabel=="应用内录音")
            check(store.local(job.file.uri)!!.readBytes().contentEquals(payload))
            db.finish(job.id,"synthetic transcript")
            db=Catalog(root)
            db.acceptShared(store.inventory()+shares.inventory(),reconcile=true)
            check(db.read(job.id)=="synthetic transcript")
            check(db.snapshot().items.count{it.file.uri==captured.uri}==1)
            check(db.snapshot().items.any{it.sourceLabel=="分享导入"&&it.file.uri==imported.uri})
            check(runCatching{store.receive("空音频",0,2,{ByteArray(0).inputStream()}, {})}.isFailure)
            check(store.inventory().size==1)
            println("PASS foreground-mic receipt isolated from shares; replay source, playable bytes, dedup and atomic empty failure (synthetic)")
        }finally{dir.deleteRecursively()}
    }
}
