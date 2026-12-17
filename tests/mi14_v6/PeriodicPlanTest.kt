package cn.tingxu.lab

object PeriodicPlanTest {
    @JvmStatic fun main(args:Array<String>){
        var calls=0
        fun plan(p:PlanState,on:Boolean,pending:Boolean?,now:Long,trigger:PlanTrigger=PlanTrigger.FOREGROUND,success:Boolean=true)=
            reconcilePlan(p,on,pending,now,trigger){calls++;success}
        val blank=PlanState()
        val disabled=plan(blank,false,false,1000)
        check(calls==0&&disabled.status==PlanStatus.OFF&&!disabled.outage)
        val first=plan(blank,true,false,1000)
        check(calls==1&&first.status==PlanStatus.REGISTERED&&first.lostAt==0L&&first.registeredAt==1000L)
        val healthy=plan(first,true,true,1100,PlanTrigger.BOOT)
        check(calls==1&&healthy==first)
        println("PASS first registration is not a lost plan; existing schedule is not duplicated on boot or foreground entry")

        val gap=plan(healthy,true,false,2000,success=false)
        check(calls==2&&gap.status==PlanStatus.MISSING&&gap.outage&&gap.lostAt==2000L&&gap.restoredAt==0L)
        val repeated=plan(gap,true,false,2100,success=false)
        check(calls==2&&repeated==gap)
        val recovered=plan(repeated,true,false,2200,PlanTrigger.MANUAL)
        check(calls==3&&recovered.status==PlanStatus.REGISTERED&&!recovered.outage&&recovered.lostAt==2000L&&recovered.restoredAt==2200L)
        val reopened=PlanState.decode(recovered.encode())
        check(reopened==recovered&&plan(reopened,true,true,2300)==reopened)
        println("PASS missing plan is durable across reopen, failed attempts are throttled, explicit retry records actual re-registration")

        val unknown=plan(reopened,true,null,2400,PlanTrigger.UPDATE)
        check(calls==3&&unknown.status==PlanStatus.UNKNOWN&&unknown.lostAt==recovered.lostAt&&!unknown.outage)
        val off=plan(reopened,false,false,2500,PlanTrigger.CONFIG)
        val later=plan(off,true,false,2600,PlanTrigger.CONFIG)
        check(later.lostAt==0L&&later.status==PlanStatus.REGISTERED&&calls==4)
        val failedFirst=plan(blank,true,false,2800,PlanTrigger.UPDATE,success=false)
        check(failedFirst.status==PlanStatus.NOT_REGISTERED&&!failedFirst.outage&&failedFirst.lostAt==0L)
        check(PlanState.decode("broken")==blank)
        println("PASS scheduler query failure is not loss; disabled sources do not auto-register; first registration failure is not recovery")

        val c=ExecutionPoint(ExecutionMode.CONTINUOUS,true,true,1)
        val p=c.copy(mode=ExecutionMode.PERIODIC)
        val f=c.copy(mode=ExecutionMode.FRONT,dark=false,keyguard=false)
        val pendingRetry=c.copy(revision=2)
        check(completionKind(RecoveryMark.NONE,c,c,c,discovered=c)==CompletionKind.LOCKED_CONTINUOUS)
        check(completionKind(RecoveryMark.NONE,p,p,p,discovered=p)==CompletionKind.LOCKED_PERIODIC)
        for(d in listOf(null,f,p,pendingRetry,c.copy(stable=false),c.copy(keyguard=false))){
            check(completionKind(RecoveryMark.NONE,c,c,c,discovered=d)==CompletionKind.SCREEN_UNVERIFIED)
        }
        check(completionKind(RecoveryMark.REOPEN,c,c,c,discovered=c)==CompletionKind.RECOVERED_BACKGROUND)
        println("PASS discovery must be in the same locked window; unknown, mixed and reopen samples earn zero locked credit")

        val exact=EvidenceTrace("a-1734355666",13,c,15,c,17,c,19,c,CompletionKind.LOCKED_CONTINUOUS)
        val line=exact.line()
        check(line.contains("样本=a-1734355666")&&line.contains("发现")&&line.contains("开始")&&line.contains("识别")&&line.contains("保存"))
        check(line.count{it=='\n'}==0)
        check(runCatching{exact.copy(token="customer-names-or-file.wav").line()}.isFailure)
        check(evidenceToken("tx051-b-1734355666.wav","0123456789abcd")=="b-1734355666")
        check(evidenceToken("私人文件.wav","0123456789abcd")=="01234567")
        println("PASS per-sample evidence records irreversible-save phase and fixed QA token without storing filenames")
    }
}

