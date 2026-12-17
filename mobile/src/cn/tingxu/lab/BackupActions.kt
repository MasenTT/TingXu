package cn.tingxu.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

internal class BackupActions(private val activity:Activity){
    companion object{
        const val SAVE=65
        const val VERIFY=66
        private val safeName=Regex("txb-[0-9]+[.]txb")
    }
    private data class Staged(val encrypted:File,val receipt:EncryptedBackup.Receipt)
    private val worker=Executors.newSingleThreadExecutor()
    private var pending:Staged?=null
    private var working=false
    private var picking=false
    private var prompt:AlertDialog?=null
    private val app=activity.applicationContext
    private fun active()=!activity.isDestroyed&&!activity.isFinishing
    private fun tip(s:String){if(active())Toast.makeText(activity,s,Toast.LENGTH_LONG).show()}
    private fun dp(n:Int)=((activity.resources.displayMetrics.density*n)+.5f).toInt()
    private fun label(s:String)=TextView(activity).apply{text=s;setPadding(0,dp(4),0,dp(8))}
    private fun describe(e:Exception,otherwise:String)=if(e is BackupProblem)e.message?:otherwise else otherwise

    fun saveState(b:Bundle){
        pending?.let{
            b.putString("txBackupFile",it.encrypted.name)
            b.putLong("txBackupBytes",it.receipt.bytes)
            b.putByteArray("txBackupDigest",it.receipt.sha256)
        }
        b.putBoolean("txBackupPicker",picking)
    }
    fun restore(b:Bundle?){
        picking=b?.getBoolean("txBackupPicker")==true
        val name=b?.getString("txBackupFile")
        val hash=b?.getByteArray("txBackupDigest")
        val bytes=b?.getLong("txBackupBytes")?:0
        if(name!=null&&safeName.matches(name)&&hash?.size==32&&bytes>0){
            val file=File(app.cacheDir,name)
            if(file.isFile&&file.length()==bytes)pending=Staged(file,EncryptedBackup.Receipt(bytes,hash))
        }
        val now=System.currentTimeMillis()
        app.cacheDir.listFiles()?.filter{it!=pending?.encrypted&&safeName.matches(it.name)&&now-it.lastModified()>86400000L}
            ?.forEach{it.delete()}
    }
    fun destroy(){
        prompt?.dismiss()
        if(activity.isFinishing){pending?.encrypted?.delete();pending=null}
        worker.shutdownNow()
    }
    private fun idle():Boolean{
        if(working||picking||pending!=null||prompt!=null){tip("已有一项备份操作正在进行");return false}
        return true
    }

    fun export(json:String,label:String,source:String,recordedAt:Long,audio:Uri?,bytes:Long?){
        if(!idle())return
        password(
            title="导出加密备份",
            message="只备份这一条转写稿。可选带上原音。备份密码不会保存，忘记密码后无法恢复。",
            repeat=true,
            allowAudio=audio!=null&&audio.scheme in setOf("content","file")
                &&(bytes==null||bytes<=EncryptedBackup.MAX_AUDIO)
        ){pass,include->
            working=true
            tip("正在本机加密…")
            worker.execute{
                var scratch:File?=null
                try {
                    val file=File.createTempFile("txb-",".txb",app.cacheDir)
                    scratch=file
                    val sourceAudio=if(include){
                        val recorded=audio?:throw BackupProblem("原音不可用，未生成备份")
                        BackupAudio(EncryptedBackup.suffix(label),bytes){
                            app.contentResolver.openInputStream(recorded)?:throw BackupProblem("原音不可用，未生成备份")
                        }
                    }else null
                    FileOutputStream(file).use {
                        EncryptedBackup.write(it,pass,label,source,recordedAt,json,sourceAudio)
                        it.fd.sync()
                    }
                    // Validate before offering any destination. Password is trimmed from
                    // memory before the system destination picker takes over.
                    EncryptedBackup.verify(file.inputStream(),pass)
                    val receipt=EncryptedBackup.receipt(file.inputStream())
                    activity.runOnUiThread{
                        working=false
                        if(!active()){file.delete();return@runOnUiThread}
                        pending=Staged(file,receipt);picking=true
                        val time=java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.ROOT).format(java.util.Date())
                        try{activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
                            type="application/octet-stream";addCategory(Intent.CATEGORY_OPENABLE)
                            putExtra(Intent.EXTRA_TITLE,"听叙备份-"+time+".txb")
                        },SAVE)}catch(_:Exception){
                            pending=null;picking=false;file.delete();tip("无法打开系统保存位置")
                        }
                    }
                }catch(e:Exception){
                    scratch?.delete()
                    val message=describe(e,"无法生成备份，请检查存储空间或原音权限")
                    activity.runOnUiThread{working=false;tip(message)}
                }finally{pass.fill('\u0000')}
            }
        }
    }
    fun chooseVerify(){
        if(!idle())return
        picking=true
        try{activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
        },VERIFY)}catch(_:Exception){picking=false;tip("无法打开系统文件选择器")}
    }

    fun handle(code:Int,result:Int,data:Intent?):Boolean{
        if(code!=SAVE&&code!=VERIFY)return false
        picking=false
        val uri=data?.data?.takeIf{result==Activity.RESULT_OK&&it.scheme=="content"}
        if(code==SAVE){
            val stage=pending
            pending=null
            if(uri==null){stage?.encrypted?.delete();return true}
            if(stage==null){tip("本机待保存文件已失效，没有写入内容。请重新导出。");return true}
            working=true
            tip("正在保存并回读校验…")
            worker.execute{
                val answer=try{
                    EncryptedBackup.deliver(stage.encrypted,stage.receipt,object:EncryptedBackup.Destination{
                        override fun openForWrite()=app.contentResolver.openOutputStream(uri,"wt")
                            ?:throw BackupProblem("无法打开所选位置")
                        override fun openForVerification()=app.contentResolver.openInputStream(uri)
                            ?:throw BackupProblem("所选位置无法回读")
                    })
                    "加密备份已保存并通过回读校验。若选的是网盘，同步状态以网盘应用为准。"
                }catch(e:Exception){describe(e,"无法验证加密备份是否保存")}
                finally{stage.encrypted.delete()}
                activity.runOnUiThread{working=false;tip(answer)}
            }
        }else if(uri!=null){
            password("验证加密备份","选择的文件只在本机验证，不写入录音库。",repeat=false,allowAudio=false){pass,_->
                working=true;tip("正在验证备份…")
                worker.execute{
                    val verified=runCatching{
                        val input=app.contentResolver.openInputStream(uri)?:throw BackupProblem("所选文件不可读")
                        val info=EncryptedBackup.verify(input,pass)
                        val preview=Exporter.render(JSONObject(info.json),false).take(3000)
                        val original=if(info.audioSuffix!=null)"包含原音（"+(info.audioBytes/1024L)+" KiB）" else "仅含文稿"
                        val ts=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.ROOT).format(java.util.Date(info.created))
                        info.label+"\n"+info.source+" · "+ts+"\n"+original+"\n\n"+preview
                    }
                    pass.fill('\u0000')
                    activity.runOnUiThread{
                        working=false
                        if(active())verified.fold(onSuccess={text->
                            AlertDialog.Builder(activity).setTitle("备份验证通过").setMessage(text)
                                .setPositiveButton("关闭",null).show()
                        },onFailure={e->tip(if(e is Exception)describe(e,"无法验证备份文件") else "无法验证备份文件")})
                    }
                }
            }
        }
        return true
    }

    private fun password(title:String,message:String,repeat:Boolean,allowAudio:Boolean,finish:(CharArray,Boolean)->Unit){
        fun input(hintText:String)=EditText(activity).apply{
            hint=hintText
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface=Typeface.DEFAULT
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            isSingleLine=true
            filters=arrayOf(android.text.InputFilter.LengthFilter(256))
        }
        val first=input("备份密码")
        val second=if(repeat)input("再输一次备份密码")else null
        val include=if(allowAudio)CheckBox(activity).apply{text="同时备份原音";isChecked=false}else null
        val inner=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(22),dp(5),dp(22),dp(12))
            addView(label(message));addView(first)
            second?.let{addView(it)}
            include?.let{addView(it)}
        }
        val dialog=AlertDialog.Builder(activity).setTitle(title).setView(ScrollView(activity).apply{addView(inner)})
            .setNegativeButton("取消",null).setPositiveButton(if(repeat)"生成加密文件" else "验证",null).create()
        prompt=dialog
        dialog.setOnDismissListener{
            first.text?.clear()
            second?.text?.clear()
            if(prompt===dialog)prompt=null
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                fun secret(field:EditText)=CharArray(field.text.length).also{field.text.getChars(0,it.size,it,0)}
                val pass=secret(first)
                val again=second?.let(::secret)
                val correct=if(repeat)EncryptedBackup.validPassword(pass)&&again?.contentEquals(pass)==true else pass.isNotEmpty()
                again?.fill('\u0000')
                if(!correct){
                    pass.fill('\u0000')
                    first.error=if(repeat)"请填写至少 12 个字符且两次一致的密码" else "请输入备份密码"
                    return@setOnClickListener
                }
                val selected=include?.isChecked==true
                dialog.dismiss()
                finish(pass,selected)
            }
        }
        dialog.show()
    }
}

