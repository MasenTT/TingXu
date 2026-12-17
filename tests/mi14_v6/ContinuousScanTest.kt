package cn.tingxu.lab

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object ContinuousScanTest{
    @JvmStatic fun main(args:Array<String>){
        val workers=Executors.newFixedThreadPool(3)
        val gates=BoundedProviderReads<String>(workers)
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val leaves=CountDownLatch(1)
        val cancelled=AtomicInteger()
        try{
            val timed=runCatching{
                gates.read("recorder",45L,onTimeout={cancelled.incrementAndGet()}){
                    entered.countDown();try{release.await();42}finally{leaves.countDown()}
                }
            }.exceptionOrNull()
            check(entered.await(2,TimeUnit.SECONDS)&&timed is ProviderReadDeadline&&cancelled.get()==1)
            repeat(5){check(runCatching{gates.read("recorder",50L){error("Duplicate")}}.exceptionOrNull() is ProviderReadInFlight)}
            check(gates.read("wechat",900L){17}==17)
            check(gates.read("phone",900L){23}==23)
            println("PASS stalled recording provider times out, is quarantined without duplicate reads, and cannot prevent other sources")
            release.countDown()
            check(leaves.await(2,TimeUnit.SECONDS))
            var yes=false
            repeat(12){
                if(!yes){
                    yes=runCatching{gates.read("recorder",500L){5}==5}.getOrDefault(false)
                    if(!yes)Thread.sleep(15L)
                }
            }
            check(yes)
            check(runCatching{gates.read("recorder",500L){throw SecurityException()}}.exceptionOrNull() is SecurityException)
            println("PASS late result never returns as scan success; later provider recovery works and permission errors stay typed")
        }finally{release.countDown();workers.shutdownNow()}

        check(notificationScanDelay(now=1000L,lastStarted=null)==0L)
        check(notificationScanDelay(now=1300L,lastStarted=1000L)==7700L)
        check(notificationScanDelay(now=9050L,lastStarted=1000L)==0L)
        check(notificationScanDelay(now=900L,lastStarted=1000L)==0L)
        check(continuousMinutes(5)==5&&continuousMinutes(30)==30&&continuousMinutes(60)==60&&continuousMinutes(Int.MAX_VALUE)==30)
        println("PASS provider notifications are rate limited and user-visible 5/30/60 minute sessions are bounded")

        val initial=ExecutionClock(10000L,8000L)
        check(cpuSleepGap(initial,ExecutionClock(30100L,27900L))==200L)
        check(cpuSleepGap(initial,ExecutionClock(120000L,9000L))==109000L)
        check(cpuSleepGap(initial,ExecutionClock(99,100))==0L)
        println("PASS elapsed minus uptime identifies long CPU suspend separately from screen/AOD or event-loop delay")
    }
}

