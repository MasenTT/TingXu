package cn.tingxu.lab
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object Edits {
    fun name(d:JSONObject,id:Int):String {
        if(id<0)return "待确认"
        return d.optJSONObject("speakerNames")?.optString(id.toString())?.takeIf{it.isNotBlank()}?:"说话人 "+('A'+id)
    }
    fun rename(d:JSONObject,id:Int,name:String){
        val names=d.optJSONObject("speakerNames")?:JSONObject()
        names.put(id.toString(),name.trim().take(36));d.put("speakerNames",names)
    }
    fun move(d:JSONObject,from:Int,to:Int,swap:Boolean){
        val turns=d.getJSONArray("turns")
        for(i in 0 until turns.length()){
            val t=turns.getJSONObject(i)
            when(t.getInt("speaker")){
                from->t.put("speaker",to)
                to->if(swap)t.put("speaker",from)
            }
        }
    }
    fun split(turns:JSONArray,index:Int,offset:Int):JSONArray{
        val t=turns.getJSONObject(index)
        val text=t.getString("text")
        require(offset in 1 until text.length && !text[offset].isLowSurrogate()){"将光标放在句子中间"}
        val a=t.getInt("start");val b=t.getInt("end")
        require(b-a>=2)
        val mid=(a+(b-a).toLong()*offset/text.length).toInt().coerceIn(a+1,b-1)
        val left=JSONObject(t.toString()).put("end",mid).put("text",text.substring(0,offset))
        val right=JSONObject(t.toString()).put("start",mid).put("text",text.substring(offset))
        val out=JSONArray()
        val list=(0 until turns.length()).filter{it!=index}.map{turns.getJSONObject(it)}+listOf(left,right)
        list.sortedBy{it.getInt("start")}.forEach{out.put(it)}
        return out
    }
    fun merge(turns:JSONArray,index:Int){
        require(index+1<turns.length()){"已是最后一段"}
        val a=turns.getJSONObject(index);val b=turns.getJSONObject(index+1)
        require(a.getInt("speaker")==b.getInt("speaker")){"只能合并同一说话人"}
        a.put("end",maxOf(a.getInt("end"),b.getInt("end")))
        a.put("text",a.getString("text")+b.getString("text"))
        turns.remove(index+1)
    }
    fun srt(d:JSONObject):String=buildString{
        fun time(ms:Int)=String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",ms/3600000,ms/60000%60,ms/1000%60,ms%1000)
        val turns=d.getJSONArray("turns")
        for(i in 0 until turns.length()){
            val t=turns.getJSONObject(i)
            appendLine((i+1).toString())
            appendLine(time(t.getInt("start"))+" --> "+time(t.getInt("end")))
            appendLine(name(d,t.getInt("speaker"))+"　"+t.getString("text").replace(Regex("[\\r\\n]+")," "))
            appendLine()
        }
    }
}
