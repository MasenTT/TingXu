package cn.tingxu.lab

import android.app.job.*
import android.content.ComponentName
import android.content.Context

class ScanJob:JobService(){
    private var active:JobParameters?=null
    override fun onStartJob(params:JobParameters):Boolean{
        active=params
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
        Watch.get(this).stopBackground(params)
        return false
    }
    companion object{
        private const val ID=4319
        fun schedule(ctx:Context,on:Boolean):Boolean{
            val scheduler=ctx.getSystemService(JobScheduler::class.java)
            if(!on){scheduler.cancel(ID);return false}
            if(scheduler.getPendingJob(ID)!=null)return true
            val spec=JobInfo.Builder(ID,ComponentName(ctx,ScanJob::class.java))
                .setPeriodic(15*60*1000L).setPersisted(true).build()
            return scheduler.schedule(spec)==JobScheduler.RESULT_SUCCESS
        }
    }
}
