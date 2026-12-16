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
        val duration=if(intent.getIntExtra("minutes",30)==60)3600000L else 1800000L
        try{
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"持续扫描",NotificationManager.IMPORTANCE_LOW))
            check(allowed(this))
            val open=PendingIntent.getActivity(this,0,Intent(this,StopPanel::class.java),PendingIntent.FLAG_IMMUTABLE)
            val stop=PendingIntent.getService(this,1,Intent(this,Listening::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
            val until=System.currentTimeMillis()+duration
            val time=SimpleDateFormat("HH:mm",Locale.CHINA).format(Date(until))
            val note=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("听叙 · 正在扫描本地录音").setContentText("点此管理或停止 · "+time+" 结束")
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
                .setForegroundServiceBehaviorIfAvailable()
                .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"停止扫描",stop).build()).build()
            startForeground(ID,note)
            lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TingXu:localFiles")
            lock!!.acquire(duration)
            end=SystemClock.elapsedRealtime()+duration
            watch.listen(this,until)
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
        if(end!=0L)watch.unlisten(this,reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

// No paths, names, audio, transcript text or exception messages are stored here.
class ScanDiary(ctx:Context){
    private val p=ctx.getSharedPreferences("scan_diary",Context.MODE_PRIVATE)
    val events get()=p.getString("events","").orEmpty()
    val scanned get()=p.getLong("scan",0)
    val done get()=p.getLong("done",0)
    val recovered get()=p.getLong("recovered",0)
    val background get()=p.getLong("background",0)
    val catchup get()=p.getLong("catchup",0)
    val locked get()=p.getLong("locked",0)
    private val fmt=SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA)
    fun log(message:String){
        val line=fmt.format(Date())+"  "+message
        p.edit().putString("events",(line+"\n"+events).lineSequence().take(40).joinToString("\n")).apply()
        android.util.Log.i("TXScan",message)
    }
    fun mark(key:String,at:Long){p.edit().putLong(key,at).apply()}
    fun session(on:Boolean){p.edit().putBoolean("session",on).apply()}
    fun recover(){
        if(p.getBoolean("session",false)){session(false);log("上次持续扫描中断，请按需重新开启")}
    }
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
