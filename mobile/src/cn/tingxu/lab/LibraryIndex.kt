package cn.tingxu.lab

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

data class Summary(val preview:String,val length:Int,val review:Int,val star:Boolean,val client:String,val title:String,val uid:String="")
class LibraryIndex(root:File){
    private val db=SQLiteDatabase.openOrCreateDatabase(File(root,"recordings.db"),null)
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS recordings(id TEXT PRIMARY KEY,body TEXT NOT NULL DEFAULT '',duration INTEGER DEFAULT 0,review INTEGER DEFAULT 0,star INTEGER DEFAULT 0,client TEXT NOT NULL DEFAULT '',title TEXT NOT NULL DEFAULT '')")
        schema()
    }
    private fun atomic(action:()->Unit){
        db.beginTransaction()
        try{action();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    private fun schema()=atomic{
        db.execSQL("CREATE TABLE IF NOT EXISTS people(uid TEXT PRIMARY KEY,name TEXT NOT NULL,phones TEXT NOT NULL,aliases TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS links(rid TEXT PRIMARY KEY,uid TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS discovered(rid TEXT PRIMARY KEY,stamp INTEGER NOT NULL)")
        if(db.version<1){
            // Preserve name groups from 0.4.x. New profiles never use a name as their identifier.
            db.execSQL("INSERT INTO people SELECT lower(hex(randomblob(16))),client,'','' FROM recordings WHERE client<>'' GROUP BY client")
            db.execSQL("INSERT INTO links SELECT r.id,coalesce(p.uid,'') FROM recordings r LEFT JOIN people p ON p.name=r.client")
            db.version=1
        }
    }
    fun profiles():Map<String,Customer>{
        val out=linkedMapOf<String,Customer>()
        db.rawQuery("SELECT uid,name,phones,aliases FROM people ORDER BY name,uid",null).use{c->
            fun unpack(i:Int)=c.getString(i).split('\n').filter{it.isNotBlank()}
            while(c.moveToNext()){
                val key=c.getString(0)
                out[key]=Customer(key,c.getString(1),unpack(2),unpack(3))
            }
        }
        return out
    }
    fun saveCustomer(p:Customer,record:String?=null)=atomic{
        require(p.name.isNotBlank()&&p.name.length<=80){"姓名需为 1 到 80 个字符"}
        require(p.phones.all{Identity.normal(it)==it}){"请核对手机号"}
        require(p.aliases.all{it.isNotBlank()&&it.none(Char::isWhitespace)&&'_' !in it&&!it.all(Char::isDigit)}){"微信标识不支持空格、下划线或纯数字"}
        val others=profiles().values.filter{it.id!=p.id}
        require(others.none{a->a.phones.any{it in p.phones}}){"手机号已由其他客户使用，请先核对"}
        require(others.none{a->a.aliases.any{it in p.aliases}}){"微信标识已由其他客户使用"}
        db.execSQL("INSERT OR REPLACE INTO people VALUES(?,?,?,?)",arrayOf(p.id,p.name,p.phones.joinToString("\n"),p.aliases.joinToString("\n")))
        db.execSQL("UPDATE recordings SET client=? WHERE id IN (SELECT rid FROM links WHERE uid=?)",arrayOf(p.name,p.id))
        if(record!=null)assign(record,p)
    }
    private fun assign(id:String,p:Customer?){
        db.execSQL("INSERT OR REPLACE INTO links VALUES(?,?)",arrayOf(id,p?.id.orEmpty()))
        db.execSQL("UPDATE recordings SET client=? WHERE id=?",arrayOf(p?.name.orEmpty(),id))
    }
    fun bind(id:String,uid:String)=atomic{
        assign(id,if(uid.isEmpty())null else requireNotNull(profiles()[uid]){"客户已删除"})
    }
    fun forgetCustomer(uid:String)=atomic{
        db.execSQL("UPDATE recordings SET client='' WHERE id IN (SELECT rid FROM links WHERE uid=?)",arrayOf(uid))
        db.execSQL("UPDATE links SET uid='' WHERE uid=?",arrayOf(uid))
        db.execSQL("DELETE FROM people WHERE uid=?",arrayOf(uid))
    }
    fun discovered(items:List<Item>,at:Long){
        if(items.isEmpty())return
        atomic{
            db.compileStatement("INSERT OR IGNORE INTO discovered VALUES(?,?)").use{stmt->
                for(t in items){stmt.bindString(1,t.id);stmt.bindLong(2,at);stmt.executeInsert()}
            }
        }
    }
    fun firstSeen(id:String)=db.rawQuery("SELECT stamp FROM discovered WHERE rid=?",arrayOf(id)).use{if(it.moveToFirst())it.getLong(0) else 0L}
    fun auto(items:List<Item>){
        if(items.isEmpty())return
        val linked=HashSet<String>()
        if(items.size>1)db.rawQuery("SELECT rid FROM links",null).use{c->while(c.moveToNext())linked.add(c.getString(0))}
        else if(db.rawQuery("SELECT 1 FROM links WHERE rid=?",arrayOf(items.first().id)).use{it.moveToFirst()})return
        val fresh=items.filterNot{it.id in linked}
        if(fresh.isEmpty())return
        val customers=profiles().values
        atomic{for(t in fresh)assign(t.id,Identity.match(t,customers))}
    }
    fun close()=db.close()
    private fun ensure(id:String)=db.execSQL("INSERT OR IGNORE INTO recordings(id) VALUES(?)",arrayOf(id))
    fun index(id:String,d:JSONObject){
        val a=d.getJSONArray("turns")
        val text=(0 until a.length()).joinToString("\n"){a.getJSONObject(it).getString("text")}
        ensure(id)
        db.execSQL("UPDATE recordings SET body=?,duration=?,review=? WHERE id=?",
            arrayOf(text,d.optInt("durationMs"),d.getJSONArray("review").length(),id))
    }
    fun set(id:String,field:String,value:String){
        require(field in listOf("star","client","title"))
        ensure(id)
        db.execSQL("UPDATE recordings SET $field=? WHERE id=?",arrayOf(value.trim().take(128),id))
    }
    fun remove(id:String)=atomic{
        db.execSQL("DELETE FROM links WHERE rid=?",arrayOf(id))
        db.execSQL("DELETE FROM recordings WHERE id=?",arrayOf(id))
    }
    fun summaries():Map<String,Summary>{
        val metadata=hashMapOf<String,Summary>()
        db.rawQuery("SELECT id,substr(body,1,84),duration,review,star,client,title,coalesce(links.uid,'') FROM recordings LEFT JOIN links ON recordings.id=links.rid",null).use{c->
            while(c.moveToNext())metadata[c.getString(0)]=Summary(c.getString(1),c.getInt(2),c.getInt(3),c.getInt(4)!=0,c.getString(5),c.getString(6),c.getString(7))
        }
        return metadata
    }
    fun search(q:String):Map<String,String>{
        val hits=hashMapOf<String,String>()
        if(q.isEmpty())return hits
        // SQLite lower() folds ASCII only. Never materialize a second copy of
        // each long Chinese transcript if case folding cannot change the match.
        val pos=if(q.any{it in 'a'..'z'||it in 'A'..'Z'})"instr(lower(body),lower(?))" else "instr(body,?)"
        db.rawQuery("SELECT id,substr(body,max(1,$pos-13),70) FROM recordings WHERE $pos>0",arrayOf(q,q)).use{c->
            while(c.moveToNext())hits[c.getString(0)]=c.getString(1)
        }
        return hits
    }
}
