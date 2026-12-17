package cn.tingxu.lab

/** All positions refer to the current visible transcript, not its machine original. */
internal data class ReaderLine(val index:Int,val speaker:Int,val start:Int,val end:Int,val text:String)
internal data class ReaderFilter(val needle:String="",val speaker:Int?=null,val leads:Boolean=false){
    val active get()=needle.isNotBlank()||speaker!=null||leads
}
internal data class ReaderHit(val line:ReaderLine,val quote:String)
internal object ReaderGuide {
    const val pageSize=24
    fun first(count:Int,index:Int)=if(count<=0)0 else index.coerceIn(0,count-1)/pageSize*pageSize

    // Deliberately conservative Chinese cue matching. No generated deadlines,
    // inferred real identities or automatic writes; return verbatim text only.
    private val avoid=Regex("不要|不用|不必|不需要|不再|不能|不会|不打算|别|暂缓|取消|已完成|已经|不确定|没有|尚未|如果|假如|可能|考虑一下|不方便|无需|拒绝|是否|吗|[？?]")
    private val prompt=Regex("请|麻烦|帮我|我会|我们会|我来|我负责|我这边|记得|需要|务必|烦请|安排一下|我明天|我今天|我下周")
    private val action=Regex("发给|发一|发送|发出|发下|发过|发来|回复|联系|确认|通知|提交|提供|准备|安排|对接|跟进|补充|更新|处理|反馈|交给|核对|测试|开会|回电|查一下|检查|整理|落实|寄出|交付|回访|支付|报价")
    private val split=Regex("[^。！？；!?;\\n]+[。！？；!?;]?")
    fun cue(text:String,needle:String=""):String?{
        if(!prompt.containsMatchIn(text))return null
        return split.findAll(text).map{it.value.trim()}.firstOrNull{
            it.length in 4..220 && !avoid.containsMatchIn(it) && prompt.containsMatchIn(it) &&
                action.containsMatchIn(it) && it.contains(needle,true)
        }
    }
    fun hits(lines:List<ReaderLine>,f:ReaderFilter):List<ReaderHit>{
        val q=f.needle.trim()
        return lines.mapNotNull{line->
            if(f.speaker!=null&&line.speaker!=f.speaker||!line.text.contains(q,true))null
            else if(f.leads)cue(line.text,q)?.let{ReaderHit(line,it)}
            else ReaderHit(line,line.text)
        }
    }
    fun excerpt(s:String,q:String,limit:Int=86):String{
        if(s.length<=limit)return s
        val hit=if(q.isBlank())0 else s.indexOf(q,ignoreCase=true).coerceAtLeast(0)
        var from=(hit-13).coerceIn(0,s.length-limit)
        if(from>0&&s[from].isLowSurrogate())from--
        var to=(from+limit).coerceAtMost(s.length)
        if(to<s.length&&s[to].isLowSurrogate())to--
        return (if(from>0)"…" else "")+s.substring(from,to)+(if(to<s.length)"…" else "")
    }
    fun occurrences(text:String,needle:String):List<Int>{
        if(needle.isBlank())return emptyList()
        val out=ArrayList<Int>()
        var from=0
        while(from<=text.length-needle.length){
            val hit=text.indexOf(needle,from,true)
            if(hit<0)break
            out.add(hit);from=hit+needle.length
        }
        return out
    }
    fun next(indices:List<Int>,current:Int,forward:Boolean):Int?{
        if(indices.isEmpty())return null
        return if(forward)indices.firstOrNull{it>current}?:indices.first()
        else indices.lastOrNull{it<current}?:indices.last()
    }
    fun note(existing:String,who:String,time:String,quote:String):String{
        val exact="【$time】$who："+quote.trim()
        return when{
            existing.lines().any{it==exact}->existing
            existing.isBlank()->exact
            else->existing.trimEnd()+"\n"+exact
        }
    }
    fun sourceTime(note:String):Int?{
        val m=Regex("(?m)^【([0-5][0-9]):([0-5][0-9])】[^\\n]{1,36}：").findAll(note).lastOrNull()?:return null
        return (m.groupValues[1].toInt()*60+m.groupValues[2].toInt())*1000
    }
}
