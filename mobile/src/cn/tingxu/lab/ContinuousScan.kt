package cn.tingxu.lab

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class ProviderReadDeadline:Exception()
internal class ProviderReadInFlight:Exception()

// One worker per configured kind, never an unbounded queue of abandoned
// Binder calls. A late result goes to its original future, not a new scan.
internal class BoundedProviderReads<K:Any>(private val executor:Executor){
    private val inFlight=ConcurrentHashMap.newKeySet<K>()
    fun <T> read(key:K,timeoutMs:Long,onTimeout:()->Unit={},query:()->T):T{
        if(!inFlight.add(key))throw ProviderReadInFlight()
        val result=CompletableFuture<T>()
        try{
            executor.execute{
                try{result.complete(query())}
                catch(t:Throwable){result.completeExceptionally(t)}
                finally{inFlight.remove(key)}
            }
        }catch(e:Exception){inFlight.remove(key);throw e}
        try{return result.get(timeoutMs,TimeUnit.MILLISECONDS)}
        catch(e:TimeoutException){runCatching(onTimeout);throw ProviderReadDeadline()}
        catch(e:ExecutionException){throw e.cause?:e}
    }
}
internal fun continuousMinutes(requested:Int)=when(requested){5->5;60->60;else->30}
internal fun notificationScanDelay(now:Long,lastStarted:Long?):Long{
    if(lastStarted==null||now<lastStarted)return 0L
    return (8000L-(now-lastStarted)).coerceAtLeast(0L)
}
internal data class ExecutionClock(val elapsed:Long,val uptime:Long)
internal fun cpuSleepGap(previous:ExecutionClock,next:ExecutionClock):Long{
    if(next.elapsed<previous.elapsed||next.uptime<previous.uptime)return 0
    return ((next.elapsed-previous.elapsed)-(next.uptime-previous.uptime)).coerceAtLeast(0)
}
internal enum class ScanKick(val label:String){
    TIMER("扫描节拍"), SESSION("主动持续"), PROVIDER("目录变更通知"), SCREEN("屏幕状态切换"),
    RETURN("回前台"), MANUAL("手动刷新"), PERIODIC("系统定期调度"), AFTER("转写后复查"), OTHER("配置更新")
}
internal enum class ProviderResult(val label:String){
    OK("读取完成"), GRANT("无读取授权"), DEADLINE("读取超时"), IN_FLIGHT("上次读取尚未退出"),
    MISSING("目录不可访问"), ERROR("读取异常")
}

