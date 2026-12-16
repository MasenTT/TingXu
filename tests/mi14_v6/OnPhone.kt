package cn.tingxu.lab
import android.content.Context
import android.net.Uri
import java.io.File
import org.json.JSONObject

object OnPhone {
    @JvmStatic fun engine(ctx:Context,input:File,k:Int):JSONObject =
        LocalEngine.run(ctx,Uri.fromFile(input),k,0){_,_->true}
    @JvmStatic fun checkEditor(dir:File){
        val d=JSONObject(File(dir,"readback.json").readText())
        val original=d.getString("raw")
        val t=d.getJSONArray("turns")
        check(t.length()==2)
        val first=t.getJSONObject(0).getString("text")
        val cut=Edits.split(t,0,3)
        check(cut.length()==3)
        Edits.merge(cut,0)
        check(cut.length()==2&&cut.getJSONObject(0).getString("text")==first)
        d.put("turns",cut)
        Edits.rename(d,0,"测试甲")
        check(Exporter.render(d,false).contains("测试甲"))
        check(Edits.srt(d).contains(" --> ")&&Edits.srt(d).contains("测试甲"))
        Edits.move(d,0,1,true)
        check(cut.getJSONObject(1).getInt("speaker")==0)
        Edits.move(d,1,0,false)
        check(cut.getJSONObject(0).getInt("speaker")==0&&d.getString("raw")==original)
    }
    @JvmStatic fun checkIndex(dir:File){
        val db=LibraryIndex(dir)
        try{
            val d=JSONObject(File(dir,"readback.json").readText())
            for(id in listOf("phone","wechat"))db.index(id,d)
            db.set("phone","star","1")
            db.set("phone","client","甲")
            check(db.summaries()["wechat"]!!.client.isEmpty())
            db.set("wechat","client","甲")
            check(db.summaries().values.all{it.client=="甲"})
            check(db.search("蓝色").size==2&&db.search("'%").isEmpty())
            db.set("wechat","client","")
            check(db.summaries()["phone"]!!.star&&db.summaries()["wechat"]!!.client.isEmpty())
            db.remove("phone")
            check(db.search("蓝色").size==1)
            val a=Customer("person-a","同名",listOf("13900000051","13900000052"),listOf("Lin"))
            val b=Customer("person-b","同名",listOf("13900000053"),listOf("LinB"))
            db.saveCustomer(a);db.saveCustomer(b)
            check(db.profiles().size==2)
            check(runCatching{db.saveCustomer(b.copy(phones=a.phones))}.isFailure)
            check(runCatching{db.saveCustomer(b.copy(aliases=a.aliases))}.isFailure)
            check(db.profiles()[b.id]==b)
            fun item(id:String,o:Origin,name:String):Item{
                db.index(id,d)
                return Item(id,o,AudioFile("test:"+id,name,12,0),Stage.DONE,1)
            }
            val rows=listOf(
                item("a",Origin.PHONE,"同名(+86 139-0000-0051)_20261215121212.mp3"),
                item("a2",Origin.PHONE,"13900000052.m4a"),
                item("b",Origin.PHONE,"13900000053.mp3"),
                item("w",Origin.WECHAT,"wechat_Lin_20261215.m4a"),
                item("u",Origin.PHONE,"13900000051_13900000053.mp3"),
                item("other",Origin.RECORDER,"13900000051.mp3"),
                item("wx",Origin.WECHAT,"wechat_LinX.mp3"),
                item("import",Origin.PHONE,"13900000051.mp3").copy(standalone=true))
            db.discovered(rows,10);db.discovered(rows,20);check(db.firstSeen("a")==10L)
            db.auto(rows)
            val snapshot=db.summaries()
            check(rows.map{snapshot[it.id]!!.uid}==listOf(a.id,a.id,b.id,a.id,"","","",""))
            db.bind("a","");db.bind("w",b.id);db.auto(rows)
            check(db.summaries()["a"]!!.uid==""&&db.summaries()["w"]!!.uid==b.id)
            db.saveCustomer(b.copy(name="新名"));check(db.summaries()["w"]!!.client=="新名")
            db.forgetCustomer(b.id);db.auto(rows)
            check(db.summaries()["w"]!!.uid==""&&db.summaries()["b"]!!.uid==""&&db.summaries()["a2"]!!.uid==a.id)
            check(db.summaries()["w"]!!.preview.isNotEmpty())
            android.util.Log.i("TXCustomers","PASS independent IDs, collision rollback, phone + WeChat, ambiguity, unlink, rename, delete, timestamps")
        }finally{db.close()}
    }
}
