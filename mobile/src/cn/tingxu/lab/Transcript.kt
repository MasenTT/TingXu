package cn.tingxu.lab

import java.util.Locale
import org.json.JSONObject

// Same TXT layout for the system save dialog and the offline test runner.
class Transcript {
    private val text=StringBuilder()
    private var hasReview=false
    private fun stamp(ms:Int)=String.format(Locale.ROOT,"%02d:%02d",ms/60000,ms/1000%60)
    @JvmOverloads fun turn(start:Int,id:Int,words:String,alias:String?=null){
        val speaker=alias?:if(id<0)"待确认" else "说话人 "+('A'+id)
        text.appendLine(stamp(start)+"  "+speaker)
        text.appendLine(words).appendLine()
    }
    fun imbalance(){ text.appendLine("双人归属待确认，一方占识别文字的 95% 以上。") }
    fun review(start:Int,end:Int){
        if(!hasReview)text.appendLine("待核对区间")
        hasReview=true
        text.appendLine(stamp(start)+" – "+stamp(end))
    }
    override fun toString()=text.toString()
}

object Exporter {
    fun render(d:JSONObject,json:Boolean):String{
        if(json)return d.toString()
        val out=Transcript()
        val turns=d.getJSONArray("turns")
        for(i in 0 until turns.length()){
            val t=turns.getJSONObject(i)
            out.turn(t.getInt("start"),t.getInt("speaker"),t.getString("text"),Edits.name(d,t.getInt("speaker")))
        }
        if(d.optBoolean("speakerImbalance"))out.imbalance()
        val rev=d.getJSONArray("review")
        for(i in 0 until rev.length()){
            val r=rev.getJSONArray(i)
            out.review(r.getInt(0),r.getInt(1))
        }
        return out.toString()
    }
}
