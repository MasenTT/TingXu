package cn.tingxu.next

// Isolated scheduling policy. Storage and Android permission handling live outside this module.
enum class Source { RECORDER, PHONE, WECHAT_CALL }
data class Media(val source:Source,val uri:String,val size:Long,val modifiedMs:Long,val writing:Boolean=false)
data class Revision(val source:Source,val uri:String,val size:Long,val modifiedMs:Long)
data class Plan(val stable:Set<Revision>,val history:Set<Revision>,val enqueue:List<Revision>)

object Planner {
    fun scan(files:List<Media>,enabledSince:Map<Source,Long>,previous:Set<Revision>,
             selected:Set<Revision>,knownJobs:Set<Revision>,now:Long):Plan {
        val seen=linkedSetOf<Revision>()
        val history=linkedSetOf<Revision>()
        val jobs=linkedSetOf<Revision>()
        for(f in files){
            val since=enabledSince[f.source]?:continue
            if(f.uri.isBlank() || f.size<=0 || f.writing || f.modifiedMs>now)continue
            val item=Revision(f.source,f.uri,f.size,f.modifiedMs)
            if(!seen.add(item)||item in knownJobs)continue
            val old=f.modifiedMs<=since
            if(old)history.add(item)
            // Wait for two snapshots with unchanged size and mtime.
            if(item !in previous || now-f.modifiedMs<5000)continue
            if(!old || item in selected)jobs.add(item)
        }
        return Plan(seen,history,jobs.sortedBy{it.modifiedMs})
    }
}
