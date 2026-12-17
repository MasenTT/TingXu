package cn.tingxu.lab

internal enum class PlanStatus(val label:String){
    OFF("未开启录音来源"), REGISTERED("已登记，尚不代表实际执行"), NOT_REGISTERED("登记未成功"), 
    MISSING("原定期计划丢失"), UNKNOWN("系统状态暂不可读")
}
internal enum class PlanTrigger(val label:String){
    FOREGROUND("回到应用"), CONFIG("更改录音来源"), BOOT("系统投递开机完成"), UPDATE("本应用更新"), MANUAL("用户重试")
}
internal data class PlanState(
    val enabled:Boolean?=null, val status:PlanStatus=PlanStatus.UNKNOWN, val everRegistered:Boolean=false,
    val outage:Boolean=false, val lostAt:Long=0, val restoredAt:Long=0, val registeredAt:Long=0,
    val attemptedAt:Long=0, val lossTrigger:PlanTrigger=PlanTrigger.FOREGROUND
){
    fun encode()=listOf("T59",enabled?.toString()?:"-",status.name,everRegistered,outage,lostAt,restoredAt,
        registeredAt,attemptedAt,lossTrigger.name).joinToString("|")
    companion object{
        fun decode(raw:String?)=runCatching{
            val p=requireNotNull(raw).split('|')
            require(p.size==10&&p[0]=="T59")
            PlanState(p[1].let{if(it=="-")null else it.toBooleanStrict()},PlanStatus.valueOf(p[2]),
                p[3].toBooleanStrict(),p[4].toBooleanStrict(),p[5].toLong(),p[6].toLong(),
                p[7].toLong(),p[8].toLong(),PlanTrigger.valueOf(p[9]))
        }.getOrDefault(PlanState())
    }
}
internal fun reconcilePlan(previous:PlanState, enabled:Boolean,pending:Boolean?,now:Long,trigger:PlanTrigger,
                           register:()->Boolean):PlanState {
    if(!enabled)return PlanState(enabled=false,status=PlanStatus.OFF)
    val prior=if(previous.enabled==false)PlanState(enabled=true) else previous.copy(enabled=true)
    if(pending==null)return prior.copy(status=PlanStatus.UNKNOWN)
    if(pending)return prior.copy(status=PlanStatus.REGISTERED,everRegistered=true,
        outage=false,registeredAt=if(prior.outage||prior.registeredAt==0L)now else prior.registeredAt,
        restoredAt=if(prior.outage)now else prior.restoredAt)
    val missing=if(prior.everRegistered){
        prior.copy(status=PlanStatus.MISSING,outage=true,lostAt=if(prior.outage)prior.lostAt else now,
            lossTrigger=if(prior.outage)prior.lossTrigger else trigger)
    } else prior.copy(status=PlanStatus.NOT_REGISTERED)
    // Limit retries from activity churn; a deliberate retry is allowed. A clock
    // correction or a first observation of a lost schedule must not hide it.
    val wait=now>=prior.attemptedAt&&now-prior.attemptedAt<120_000L
    if(trigger!=PlanTrigger.MANUAL&&trigger!=PlanTrigger.CONFIG&&prior.attemptedAt>0&&wait&&
        (prior.status==PlanStatus.NOT_REGISTERED||prior.outage))return missing
    val attempted=missing.copy(attemptedAt=now)
    if(!register())return attempted
    return attempted.copy(status=PlanStatus.REGISTERED,everRegistered=true,outage=false,registeredAt=now,
        restoredAt=if(attempted.outage)now else attempted.restoredAt)
}

