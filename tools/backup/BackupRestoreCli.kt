package cn.tingxu.lab

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

object BackupRestoreCli {
    @JvmStatic fun main(args:Array<String>){
        if(args.size!=2){
            System.err.println("用法: java -jar TingXu-Backup-Recovery.jar 加密备份.txb 一个_不存在_的本地目录")
            kotlin.system.exitProcess(2)
        }
        val console=System.console()
        if(console==null){System.err.println("请在终端运行，密码不会写入命令行参数。");kotlin.system.exitProcess(2)}
        val pass=console.readPassword("备份密码: ")?:return
        val status=try{
            val info=restore(File(args[0]),File(args[1]),pass)
            println(if(info.audioSuffix!=null)"验证通过。文稿和原音已解密到所选新目录。" else "验证通过。文稿已解密到所选新目录。")
            0
        }catch(e:Exception){
            System.err.println(if(e is BackupProblem)e.message else "恢复失败，未提交新目录。")
            1
        }finally {pass.fill('\u0000')}
        if(status!=0)kotlin.system.exitProcess(status)
    }
    // Nothing is revealed outside the private staging directory until every
    // frame and the terminal tag have been authenticated.
    internal fun restore(inFile:File,outDir:File,pass:CharArray):BackupInfo{
        val target=outDir.absoluteFile.toPath().normalize().toFile()
        if(!inFile.isFile||target.exists()||target.parentFile?.isDirectory!=true)
            throw BackupProblem("请选择可读备份和不存在的本地新目录")
        val stage=Files.createTempDirectory(".tingxu-restore-").toFile()
        try{
            val stagedAudio=File(stage,"recording.part")
            val preview=FileOutputStream(stagedAudio).use{out->
                inFile.inputStream().use{EncryptedBackup.verify(it,pass,out)}.also{out.fd.sync()}
            }
            if(preview.audioSuffix==null)check(stagedAudio.delete())
            else Files.move(stagedAudio.toPath(),File(stage,"recording."+preview.audioSuffix).toPath(),ATOMIC_MOVE)
            FileOutputStream(File(stage,"transcript.json")).use{out->
                out.write(preview.json.toByteArray(Charsets.UTF_8));out.fd.sync()
            }
            FileOutputStream(File(stage,"recording-info.txt")).use{out->
                val details="录音名称：${preview.label}\n来源：${preview.source}\n原录音时间（Unix 毫秒）：${preview.created}\n"
                out.write(details.toByteArray(Charsets.UTF_8));out.fd.sync()
            }
            if(target.exists())throw BackupProblem("目标目录已存在，未覆盖")
            Files.move(stage.toPath(),target.toPath(),ATOMIC_MOVE)
            return preview
        }finally{stage.deleteRecursively()}
    }
}

