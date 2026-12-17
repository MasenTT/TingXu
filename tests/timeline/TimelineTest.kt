package cn.tingxu.lab

import java.nio.file.Files

object TimelineTest{
    @JvmStatic fun main(args:Array<String>){
        val dir=Files.createTempDirectory("tx-timeline-fixture").toFile()
        try{
            val first="customer-1";val second="customer-2"
            var store=CustomerTimeline(dir)
            check(store.importExamples(first)==2)
            check(store.importExamples(first)==0)
            check(store.read(second).events.isEmpty())
            check(store.importExamples(second)==2)
            check(runCatching{store.read("../other")}.isFailure)
            println("PASS stable customer identity, same-source dedup and independent import")
            val recording=TimelineEvent(TimelineKey(TimelineOrigin.RECORDING,"audio-1"),1762228000000,"合成录音","核对交期")
            val mail=TimelineExamples.records.single{it.key.source==TimelineOrigin.MAIL_EXAMPLE}
            check(runCatching{store.followUp(first,TimelineKey(TimelineOrigin.MAIL_EXAMPLE,"missing"),TimelineFollowUp("禁止伪造来源"))}.isFailure)
            store.followUp(first,mail.key,TimelineFollowUp("确认报价"))
            store.followUp(first,recording.key,TimelineFollowUp("核对交期",true))
            store=CustomerTimeline(dir)
            val snapshot=store.read(first)
            check(snapshot.events.size==2&&snapshot.events.none{it.key.source==TimelineOrigin.RECORDING})
            check(snapshot.rows(listOf(recording,recording),"").map{it.event.key.source}==listOf(
                TimelineOrigin.RECORDING,TimelineOrigin.MAIL_EXAMPLE,TimelineOrigin.WECHAT_EXAMPLE))
            check(snapshot.rows(listOf(recording),"微信 周三").single().event.key.source==TimelineOrigin.WECHAT_EXAMPLE)
            check(snapshot.rows(listOf(recording),"核对交期").single().followUp?.done==true)
            check(snapshot.rows(emptyList(),"核对交期").isEmpty())
            check(snapshot.rows(emptyList(),"邮件 报价").single().followUp?.note=="确认报价")
            check(store.read(second).rows(emptyList(),"邮件 报价").single().followUp==null)
            println("PASS source-anchored follow-up survives reopen; search, date ordering and reference-only record")
            check(store.importExamples(first)==0&&store.read(first).followUps.size==2)
            store.followUp(first,mail.key,null)
            check(CustomerTimeline(dir).read(first).followUps.size==1)
            store.remove(first)
            check(CustomerTimeline(dir).read(first).events.isEmpty()&&store.read(second).events.size==2)
            println("PASS reimport preserves annotations; delete scopes data to the selected customer")
        }finally{dir.deleteRecursively()}
    }
}
