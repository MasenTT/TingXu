package cn.tingxu.lab
object ReaderTest{
    @JvmStatic fun main(args:Array<String>){
        val data=listOf(
            ReaderLine(0,0,0,1000,"今天请把报价单发给我。"),
            ReaderLine(1,1,1000,2000,"收到。明天我会发给你。"),
            ReaderLine(2,1,2000,3000,"下周请不要付款。"),
            ReaderLine(3,-1,3000,4000,"明天下午有进展吗？"),
            ReaderLine(4,1,4000,5500,"确认这份 CRM 清单。"),
            ReaderLine(5,0,5700,6100,"如果可以，请安排一次培训。")
        )
        fun hit(f:ReaderFilter)=ReaderGuide.hits(data,f).map{it.line.index}
        check(hit(ReaderFilter())==data.indices.toList())
        check(hit(ReaderFilter("明天"))==listOf(1,3))
        check(hit(ReaderFilter("crm"))==listOf(4))
        check(hit(ReaderFilter("明天",-1))==listOf(3))
        check(hit(ReaderFilter("明天",0)).isEmpty())
        println("PASS keyword, mixed case, all, unknown and named speaker filters")
        check(hit(ReaderFilter(leads=true))==listOf(0,1))
        val result=ReaderGuide.hits(data,ReaderFilter("明天",1,true)).single()
        check(result.quote=="明天我会发给你。" && result.line.text.contains(result.quote))
        check(ReaderGuide.hits(data,ReaderFilter("收到",1,true)).isEmpty())
        for(test in listOf("请不要发给其他人。","如果他同意，请安排交付。","我不会发给他。","已经确认。","请安排一下吗？","请暂缓联系。","不需要准备材料。")){
            check(ReaderGuide.cue(test)==null){test}
        }
        println("PASS verbatim cues, cancellation, negation, conditional, uncertainty and questions")
        val note=ReaderGuide.note("旧备注","说话人 B","14:56",result.quote)
        check(note=="旧备注\n【14:56】说话人 B：明天我会发给你。")
        check(ReaderGuide.note(note,"说话人 B","14:56",result.quote)==note)
        check(ReaderGuide.sourceTime(note)==896000)
        check(ReaderGuide.sourceTime(note+"\n【00:07】说话人 A：请确认。")==7000)
        check(ReaderGuide.sourceTime("【00:75】说话人 A：请确认。")==null)
        check(ReaderGuide.sourceTime("手写跟进：12:00 开会")==null)
        println("PASS preserve earlier follow-ups, dedupe exact notes and validate cited timestamps")
        check(ReaderGuide.next(listOf(1,4,100),100,true)==1)
        check(ReaderGuide.next(listOf(1,4,100),1,false)==100)
        check(ReaderGuide.next(listOf(1,4,100),4,false)==1)
        check(ReaderGuide.next(emptyList(),4,false)==null)
        check(ReaderGuide.occurrences("发给我，再发给我","发给")==listOf(0,5))
        check(ReaderGuide.occurrences("ABab","ab")==listOf(0,2))
        check(ReaderGuide.occurrences("","").isEmpty())
        println("PASS match traversal wrap, all highlighted occurrences and empty results")
        for(count in listOf(0,1,23,24,25,600,10000)){
            for(index in -1..count){
                val start=ReaderGuide.first(count,index)
                check(start>=0&&start%ReaderGuide.pageSize==0)
                if(index in 0 until count)check(index in start until start+ReaderGuide.pageSize)
            }
        }
        check(ReaderGuide.excerpt("中文".repeat(80)+"结尾关键字","关键字").endsWith("结尾关键字"))
        val emoji=ReaderGuide.excerpt("🍎".repeat(100)+"尾段","尾段")
        check(emoji.toByteArray().toString(Charsets.UTF_8)==emoji)
        println("PASS bounded page binding, 10k-turn indexed lookup and Unicode-safe previews")
    }
}
