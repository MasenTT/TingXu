package cn.tingxu.lab

import android.app.job.*
import android.content.ComponentName
import android.content.Context

class ScanJob:JobService(){
    private var active:JobParameters?=null
    override fun onStartJob(params:JobParameters):Boolean{
        active=params
        ScanPlanRuntime.get(this).dispatch()
        Watch.get(this).background(params){
            mainExecutor.execute{
                if(active===params){
                    active=null
                    jobFinished(params,false)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        if(active===params)active=null
        ScanPlanRuntime.get(this).stopped(params)
        Watch.get(this).stopBackground(params)
        return false
    }
    companion object{
        internal const val ID=4319
        internal fun register(ctx:Context):Boolean{
            val scheduler=ctx.getSystemService(JobScheduler::class.java)
            val spec=JobInfo.Builder(ID,ComponentName(ctx,ScanJob::class.java))
                .setPeriodic(15*60*1000L).setPersisted(true).build()
            return scheduler.schedule(spec)==JobScheduler.RESULT_SUCCESS
        }
    }
}
