package cn.tingxu.lab

/** Each destination owns its filters. A detail visit must never overwrite the parent query. */
data class Browse(
    var source:Int=-1, var state:Int=0, var from:Long=0, var until:Long=Long.MAX_VALUE,
    var query:String="",var client:String="",var limit:Int=40,var y:Int=0
){
    fun filtered()=state!=0||from!=0L||until!=Long.MAX_VALUE
    fun clear(){source=-1;state=0;from=0;until=Long.MAX_VALUE;query="";limit=40;y=0}
    fun check(stage:Stage,review:Int,star:Boolean)=when(state){
        1->review>0
        2->star
        3->stage==Stage.FAILED||stage==Stage.SKIPPED
        4->stage==Stage.DONE
        else->true
    }
}
class Destinations {
    companion object { const val TASK=0;const val HISTORY=1;const val SETTINGS=2;const val READER=3;const val HOME=4;const val CLIENTS=5;const val GROUP=6 }
    private val roots=mapOf(HOME to Browse(),TASK to Browse(),SETTINGS to Browse(),CLIENTS to Browse())
    private val stack=mutableListOf(HOME to roots.getValue(HOME))
    val page get()=stack.last().first
    val browse get()=stack.last().second
    val nested get()=stack.size>1
    fun select(id:Int){
        val dest=roots.getValue(id)
        stack.clear();stack.add(id to dest)
    }
    fun push(id:Int,client:String=""){
        require(id in listOf(HISTORY,GROUP,READER))
        stack.add(id to Browse(client=client))
    }
    fun back():Boolean{
        if(!nested)return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}
fun currentTurn(start:IntArray,elapsed:Int):Int{
    var lo=0;var hi=start.size
    while(lo<hi){
        val mid=(lo+hi)/2
        if(start[mid]<=elapsed)lo=mid+1 else hi=mid
    }
    return lo-1
}
