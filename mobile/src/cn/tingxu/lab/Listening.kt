package cn.tingxu.lab

import android.app.*
import android.content.*
import android.os.*
import java.text.SimpleDateFormat
import java.util.*

// Only a visible activity starts a session. The operating system owns periodic jobs separately.
class Listening:Service(){
    companion object{
        const val CHANNEL="local_scan"
        const val STOP="cn.tingxu.lab.STOP_SCAN"
        private const val ID=4320
        fun allowed(c:Context):Boolean {
            val manager=c.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
        }
    }
    private val handler=Handler(Looper.getMainLooper())
    private val watch by lazy{Watch.get(this)}
    private var lock:PowerManager.WakeLock?=null
    private var end=0L
    private var lease:SessionLease?=null
    private var reason="持续扫描已停止"
    private val tick=object:Runnable{
        override fun run(){
            val left=end-SystemClock.elapsedRealtime()
            when{
                left<=0->reason="持续扫描已到期"
                !allowed(this@Listening)->reason="通知已关闭，持续扫描停止"
                watch.state.snapshot.folders.values.none{it.enabled}->reason="没有开启的来源，持续扫描停止"
                else->{handler.postDelayed(this,minOf(5000L,left));return}
            }
            stopSelf()
        }
    }
    override fun onBind(intent:Intent?)=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action==STOP||intent==null){stopSelf();return START_NOT_STICKY}
        if(end!=0L)return START_NOT_STICKY
        val duration=continuousMinutes(intent.getIntExtra("minutes",30))*60000L
        try{
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"持续扫描",NotificationManager.IMPORTANCE_LOW))
            check(allowed(this))
            val open=PendingIntent.getActivity(this,0,Intent(this,StopPanel::class.java),PendingIntent.FLAG_IMMUTABLE)
            val stop=PendingIntent.getService(this,1,Intent(this,Listening::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
            val started=System.currentTimeMillis()
            val until=started+duration
            val time=SimpleDateFormat("HH:mm",Locale.CHINA).format(Date(until))
            val note=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("听叙 · 正在扫描本地录音").setContentText("点此管理或停止 · "+time+" 结束")
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
                .setForegroundServiceBehaviorIfAvailable()
                .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"停止扫描",stop).build()).build()
            startForeground(ID,note)
            // Persist before enqueuing scans. Destruction is not guaranteed to
            // receive a callback, and crashes must not silently resume a session.
            lease=watch.diary.beginSession(started,until)
            lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TingXu:localFiles")
            lock!!.acquire(duration)
            end=SystemClock.elapsedRealtime()+duration
            watch.listen(this,until,lease!!.id.take(8))
            handler.post(tick)
        }catch(_:Exception){
            watch.failedSession()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun Notification.Builder.setForegroundServiceBehaviorIfAvailable()=apply{
        if(Build.VERSION.SDK_INT>=31)setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    override fun onTimeout(startId:Int,fgsType:Int){reason="系统限制了持续扫描时长";stopSelf()}
    override fun onDestroy(){
        handler.removeCallbacks(tick)
        lock?.let{if(it.isHeld)runCatching{it.release()}}
        lease?.let{ended->runCatching{watch.diary.finishSession(ended.id)}}
        if(end!=0L)watch.unlisten(this,reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

// No paths, names, audio, transcript text or exception messages are stored here.
class ScanDiary(private val ctx:Context){
    companion object { private val processKey=UUID.randomUUID().toString() }
    private val p=ctx.getSharedPreferences("scan_diary",Context.MODE_PRIVATE)
    private val checkpoint by lazy{SessionCheckpoint(java.io.File(ctx.noBackupFilesDir,"listening-checkpoint-v1"))}
    internal val interruption get()=checkpoint.state.interruption
    val pipeline get()=p.getString("pipeline510","").orEmpty()
    val scanInFlight get()=p.getString("scanInFlight510","").orEmpty()
    val pulse get()=p.getString("pulse510","").orEmpty()
    val evidence get()=p.getString("evidence59","").orEmpty()
    val events get()=p.getString("events","").orEmpty()
    val scanned get()=p.getLong("scan",0)
    val done get()=p.getLong("done",0)
    val recovered get()=p.getLong("recovered",0)
    val background get()=p.getLong("background",0)
    val catchup get()=p.getLong("catchup",0)
    val locked get()=p.getLong("locked",0)
    val periodicDispatch get()=p.getLong("periodicDispatch",0)
    val lockedContinuous get()=p.getLong("lockedContinuous",0)
    val lockedPeriodic get()=p.getLong("lockedPeriodic",0)
    val restoredResult get()=p.getLong("restoredResult",0)
    val recoveredBackground get()=p.getLong("recoveredBackground",0)
    private val fmt=SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA)
    @Synchronized fun log(message:String){
        val line=fmt.format(Date())+"  "+message
        p.edit().putString("events",(line+"\n"+events).lineSequence().take(40).joinToString("\n")).apply()
        android.util.Log.i("TXScan",message)
    }
    fun mark(key:String,at:Long){p.edit().putLong(key,at).apply()}
    @Synchronized fun scanStarted(label:String){
        p.edit().putString("scanInFlight510",label).apply()
        android.util.Log.i("TXPipeline",label)
    }
    @Synchronized fun scanFinished(cycle:String,label:String){
        val next=(sequenceOf(label)+pipeline.lineSequence().filter{it.isNotBlank()}).take(14).joinToString("\n")
        p.edit().apply{if(scanInFlight.startsWith(cycle+" "))remove("scanInFlight510")}.putString("pipeline510",next).apply()
        android.util.Log.i("TXPipeline",label)
    }
    @Synchronized fun notePulse(line:String){
        p.edit().putString("pulse510",line).apply()
        android.util.Log.i("TXPipeline",line)
    }
    @Synchronized internal fun saveEvidence(trace:EvidenceTrace){
        val line=trace.line()
        val prefix="样本="+trace.token+" · "
        val prior=evidence.lineSequence().filter{it.isNotBlank()&&!it.startsWith(prefix)}
        val next=(sequenceOf(line)+prior).take(12).joinToString("\n")
        if(!p.edit().putString("evidence59",next).commit())android.util.Log.w("TXScan","样本验收记录未能持久保存")
    }
    @Synchronized internal fun beginSession(started:Long,until:Long):SessionLease{
        recover()
        val lease=SessionLease(UUID.randomUUID().toString(),processKey,android.os.Process.myPid(),started,until)
        checkpoint.begin(lease)
        return lease
    }
    @Synchronized internal fun finishSession(id:String){checkpoint.finish(id)}
    @Synchronized fun recover(){
        val now=System.currentTimeMillis()
        val previous=checkpoint.recover(processKey,now,::reason)
        val legacy=if(p.getBoolean("session",false)){
            p.edit().remove("session").apply()
            checkpoint.migrateInterruption(now,"旧版没有记录持续扫描正常结束")
        }else null
        if(previous!=null||legacy!=null)log("上次持续扫描未正常结束 · "+(previous?:legacy)?.reason+" · 不会自动开启持续扫描")
    }
    private fun reason(lease:SessionLease):String=processExitSummary(ctx,lease.pid,lease.started)?.let{"系统记录："+it}
        ?:"系统未提供可确认的停止原因"

}

// Separate from the reader so a notification never discards a pending edit.
class StopPanel:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        AlertDialog.Builder(this).setTitle("持续扫描").setMessage("停止后仍保留定期扫描，锁屏状态下可能延迟。")
            .setNegativeButton("继续扫描"){_,_->finish()}
            .setPositiveButton("停止扫描"){_,_->stopService(Intent(this,Listening::class.java));finish()}
            .setOnCancelListener{finish()}.show()
    }
}
