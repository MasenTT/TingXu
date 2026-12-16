package cn.tingxu.next
fun main(){
    val active=mapOf(Source.PHONE to 10000L,Source.WECHAT_CALL to 10000L)
    val call=Media(Source.PHONE,"call",100,12000)
    val wx=Media(Source.WECHAT_CALL,"wx",120,11000)
    val all=listOf(call,call,wx,call.copy(uri="old",modifiedMs=8000),
        call.copy(source=Source.RECORDER),call.copy(uri="writing",writing=true))
    fun plan(previous:Set<Revision>,select:Set<Revision> = emptySet(),known:Set<Revision> = emptySet(),
             files:List<Media> = all,now:Long=20000L)=Planner.scan(files,active,previous,select,known,now)
    val a=plan(emptySet())
    check(a.enqueue.isEmpty()&&a.history.single().uri=="old"&&a.stable.size==3)
    val b=plan(a.stable)
    check(b.enqueue.map{it.uri}==listOf("wx","call"))
    check(plan(a.stable,now=13000L).enqueue.isEmpty())
    check(plan(a.stable,known=b.enqueue.toSet()).enqueue.isEmpty())
    check(plan(a.stable,a.history,b.enqueue.toSet()).enqueue.single().uri=="old")
    check(plan(a.stable,files=listOf(call.copy(size=101))).enqueue.isEmpty())
    println("PASS source filtering, settle window, growing file, deduplication, history opt-in, order")
}
