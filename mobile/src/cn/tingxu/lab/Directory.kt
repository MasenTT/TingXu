package cn.tingxu.lab

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone

data class PhoneEntry(val name:String,val phones:List<String>)
object Directory {
    fun granted(ctx:Context)=ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)==0
    fun read(ctx:Context):List<PhoneEntry>{
        check(granted(ctx)){"通讯录未授权"}
        val people=linkedMapOf<Long,Pair<String,MutableSet<String>>>()
        val projection=arrayOf(Phone.CONTACT_ID,Phone.DISPLAY_NAME,Phone.NUMBER)
        requireNotNull(ctx.contentResolver.query(Phone.CONTENT_URI,projection,null,null,null)).use{c->
            while(c.moveToNext()){
                val n=Identity.normal(c.getString(2).orEmpty())?:continue
                val name=c.getString(1)?.trim()?.takeIf{it.isNotEmpty()}?:continue
                people.getOrPut(c.getLong(0)){name to linkedSetOf()}.second.add(n)
            }
        }
        return people.values.map{PhoneEntry(it.first,it.second.sorted())}.sortedBy{it.name}
    }
}
