package cn.tingxu.lab

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager

internal class ScanPlanRuntime private constructor(private val ctx:Context){
    companion object{
        private var instance:ScanPlanRuntime?=null
        @Synchronized fun get(ctx:Context)=instance?:ScanPlanRuntime(ctx.applicationContext).also{instance=it}
    }
    private val p=ctx.getSharedPreferences("periodic_plan59",Context.MODE_PRIVATE)
    private val scheduler get()=ctx.getSystemService(JobScheduler::class.java)
    @Volatile var state=PlanState.decode(p.getString("state",null)).let{
        // Older versions did not persist intent. A historic real dispatch is
        // only provisional evidence until the user opens and confirms sources.
        if(it.enabled==null&&ctx.getSharedPreferences("scan_diary",0).getLong("periodicDispatch",0)>0L)
            it.copy(everRegistered=true) else it
    }
        private set
    val relatedExit get()=p.getString("relatedExit","").orEmpty()
    val lastStop get()=p.getString("lastStop","").orEmpty()
    val stopAt get()=p.getLong("stopAt",0L)
    @Synchronized fun reconcile(trigger:PlanTrigger,configured:Boolean?=null):PlanState{
        val previous=state
        val on=configured?:previous.enabled?:return previous
        val now=System.currentTimeMillis()
        val pending=if(!on)false else runCatching{scheduler.getPendingJob(ScanJob.ID)!=null}.getOrNull()
        if(!on&&previous.enabled!=false)runCatching{scheduler.cancel(ScanJob.ID)}
        val next=reconcilePlan(previous,on,pending,now,trigger){runCatching{ScanJob.register(ctx)}.getOrDefault(false)}
        if(next==previous)return next
        val edit=p.edit().putString("state",next.encode())
        val newLoss=next.lostAt>0&&next.lostAt!=previous.lostAt
        if(newLoss){
            val at=p.getLong("dispatchAt",0)
            val pid=p.getInt("dispatchPid",0)
            val exit=if(pid>0&&at>0&&now>=at&&now-at<=172800000L)processExitSummary(ctx,pid,at) else null
            edit.putString("relatedExit",exit.orEmpty())
        }else if(!on)edit.remove("relatedExit")
        if(!edit.commit())android.util.Log.w("TXScan","定期计划状态无法持久保存")
        state=next
        if(newLoss)android.util.Log.i("TXScan","定期计划丢失已确认 · "+trigger.label)
        if(next.restoredAt>0&&next.restoredAt!=previous.restoredAt)
            android.util.Log.i("TXScan","定期计划已重新登记 · 不代表已执行")
        else if(next.status!=previous.status)android.util.Log.i("TXScan","定期计划 · "+next.status.label)
        return next
    }
    @Synchronized fun dispatch(){
        p.edit().putLong("dispatchAt",System.currentTimeMillis()).putInt("dispatchPid",android.os.Process.myPid()).commit()
    }
    @Synchronized fun stopped(params:JobParameters){
        val reason=if(Build.VERSION.SDK_INT>=31)when(params.stopReason){
            JobParameters.STOP_REASON_USER->"系统报告用户操作相关停止"
            JobParameters.STOP_REASON_CANCELLED_BY_APP->"应用撤下了计划"
            JobParameters.STOP_REASON_BACKGROUND_RESTRICTION,JobParameters.STOP_REASON_APP_STANDBY->"系统后台限制"
            JobParameters.STOP_REASON_QUOTA->"系统执行配额"
            JobParameters.STOP_REASON_TIMEOUT,JobParameters.STOP_REASON_TIMEOUT_ABANDONED->"系统执行时限"
            JobParameters.STOP_REASON_DEVICE_STATE,JobParameters.STOP_REASON_CONSTRAINT_DEVICE_IDLE->"系统设备状态"
            else->"系统停止；原因未细分"
        } else "系统停止；当前 Android 未提供细分类"
        p.edit().putString("lastStop",reason).putLong("stopAt",System.currentTimeMillis()).commit()
        android.util.Log.i("TXScan","系统结束本次定期调度 · "+reason)
    }
    fun pendingLabel():String{
        if(state.status!=PlanStatus.REGISTERED||Build.VERSION.SDK_INT<34)return "Android 未提供更细的等待状态"
        val reason=runCatching{scheduler.getPendingJobReason(ScanJob.ID)}.getOrNull()
        return when(reason){
            JobScheduler.PENDING_JOB_REASON_EXECUTING->"系统报告正在派发执行"
            JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID->"系统当前查不到计划，返回后会复核"
            JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION,JobScheduler.PENDING_JOB_REASON_APP_STANDBY->"等待：后台活动受限"
            JobScheduler.PENDING_JOB_REASON_DEVICE_STATE,JobScheduler.PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE->"等待：设备状态或休眠"
            JobScheduler.PENDING_JOB_REASON_QUOTA->"等待：系统配额"
            JobScheduler.PENDING_JOB_REASON_USER->"等待：系统报告用户操作相关限制"
            JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY->"等待：未到最短间隔"
            else->"由系统安排；未报告详细等待原因"
        }
    }
}

internal fun processExitSummary(ctx:Context,pid:Int,since:Long):String?{
    if(Build.VERSION.SDK_INT<30||pid<=0)return null
    val now=System.currentTimeMillis()
    val info=runCatching{
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName,pid,5)
            .firstOrNull{it.timestamp in since..now}
    }.getOrNull()?:return null
    return when(info.reason){
        ApplicationExitInfo.REASON_LOW_MEMORY->"内存压力"
        ApplicationExitInfo.REASON_CRASH,ApplicationExitInfo.REASON_CRASH_NATIVE,ApplicationExitInfo.REASON_ANR->"进程异常停止"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE->"资源用量限制"
        ApplicationExitInfo.REASON_USER_REQUESTED,ApplicationExitInfo.REASON_USER_STOPPED->"请求停止，发起来源不明"
        ApplicationExitInfo.REASON_SIGNALED->"进程收到终止信号"
        else->"系统记录进程退出，原因不明"
    }
}

// A natural, OS-delivered recovery opportunity. No Watch, folder access,
// worker, notification, service, restart alarm or wake lock is started here.
class ScanPlanReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val trigger=when(intent.action){
            Intent.ACTION_BOOT_COMPLETED->PlanTrigger.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED->PlanTrigger.UPDATE
            else->return
        }
        if(context.getSystemService(UserManager::class.java).isUserUnlocked)
            ScanPlanRuntime.get(context).reconcile(trigger)
    }
}

