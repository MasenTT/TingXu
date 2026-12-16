package cn.tingxu.lab

data class Customer(val id:String,val name:String,val phones:List<String>,val aliases:List<String>){
    val badge get()=id.take(6).uppercase()
    val detail get()=listOfNotNull("编号 "+badge,phones.firstOrNull()?.let{it.take(3)+"****"+it.takeLast(4)},aliases.firstOrNull()?.let{"微信 "+it}).joinToString(" · ")
    fun contains(q:String)=name.contains(q,true)||phones.any{it.contains(q)}||aliases.any{it.contains(q,true)}
}
object Identity {
    private val cell=Regex("""(?<![0-9+])(?:(?:\+?86|0086)[ -]?)?(1[3-9]\d[ -]?\d{4}[ -]?\d{4})(?![0-9])""")
    fun normal(n:String)=cell.matchEntire(n.trim())?.groupValues?.get(1)?.filter{it.isDigit()}
    fun number(name:String):String? {
        val stem=name.substringBeforeLast('.')
        return cell.findAll(stem).mapNotNull{normal(it.value)}.distinct().singleOrNull()
    }
    // Match one explicit identity field. A display name or a partial number is not a key.
    fun alias(name:String):String?{
        val stem=name.substringBeforeLast('.')
        return Regex("""^(?:微信(?:通话|语音通话|视频通话)?|wechat|weixin|com\.tencent\.mm)[-_ ]([^_\s]+?)(?:[-_ ]\d{8,14}(?:[-_ ]\d{6})?)?$""",RegexOption.IGNORE_CASE)
            .matchEntire(stem)?.groupValues?.get(1)?.takeUnless{it.all(Char::isDigit)}
    }
    fun match(t:Item,profiles:Collection<Customer>):Customer?{
        if(t.standalone)return null
        return when(t.origin){
            Origin.PHONE->number(t.file.name)?.let{n->profiles.singleOrNull{n in it.phones}}
            Origin.WECHAT->alias(t.file.name)?.let{a->profiles.singleOrNull{a in it.aliases}}
            else->null
        }
    }
}
