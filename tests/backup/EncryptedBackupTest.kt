package cn.tingxu.lab

import java.io.*
import java.nio.ByteBuffer
import java.nio.file.Files

object EncryptedBackupTest {
    @JvmStatic fun main(args:Array<String>){
        val folder=Files.createTempDirectory("txbackup-synthetic").toFile()
        try{run(folder)}finally{folder.deleteRecursively()}
    }
    private fun run(folder:File){
        val pass="独立合成密码-snails-041".toCharArray()
        val wrong="另一个不相同的测试密码-854".toCharArray()
        val doc="""{"turns":[{"speaker":0,"text":"仅用于合成测试的句子","start":0,"end":1400}]}"""
        val audio=ByteArray(850000){i->((i%593)*11 xor i/8).toByte()}
        var copies=0
        fun make(include:Boolean,declared:Long=audio.size.toLong()):ByteArray{
            val buf=ByteArrayOutputStream()
            val open=if(include)BackupAudio("wav",declared){copies++;audio.inputStream()}else null
            EncryptedBackup.write(buf,pass,"合成普通录音","应用内录音",1740000000000L,doc,open)
            return buf.toByteArray()
        }
        val short=make(false)
        val sh=EncryptedBackup.verify(short.inputStream(),pass)
        check(copies==0&&sh.audioBytes==0L&&sh.audioSuffix==null&&sh.json==doc)
        println("PASS transcript-only export does not open or include source audio")
        val first=make(true)
        val again=make(true)
        check(copies==2&&!first.contentEquals(again))
        check(!first.toString(Charsets.UTF_8).contains("仅用于合成测试的句子"))
        check(!first.toString(Charsets.UTF_8).contains("合成普通录音"))
        val decoded=ByteArrayOutputStream()
        val info=EncryptedBackup.verify(first.inputStream(),pass,decoded)
        check(info.label=="合成普通录音"&&info.source=="应用内录音"&&info.created==1740000000000L)
        check(info.audioBytes==audio.size.toLong()&&info.audioSuffix=="wav"&&info.json==doc&&decoded.toByteArray().contentEquals(audio))
        println("PASS random salt/IV, encrypted labels, multi-frame transcript and bit-exact audio recovery")
        check(runCatching{EncryptedBackup.verify(first.inputStream(),wrong)}.exceptionOrNull() is BackupProblem)
        val wrongHeader=first.copyOf().also{it[7]=(it[7].toInt() xor 1).toByte()}
        val wrongSalt=first.copyOf().also{it[10]=(it[10].toInt() xor 1).toByte()}
        val wrongTag=first.copyOf().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
        val swapped=first.copyOf()
        val step=4+ByteBuffer.wrap(first,32,4).int+16
        System.arraycopy(first,32+step,swapped,32,step)
        System.arraycopy(first,32,swapped,32+step,step)
        for(damaged in listOf(wrongHeader,wrongSalt,wrongTag,swapped,first.copyOf(first.size-20),first+byteArrayOf(99))){
            check(runCatching{EncryptedBackup.verify(damaged.inputStream(),pass)}.exceptionOrNull() is BackupProblem)
        }
        check(runCatching{make(true,audio.size+5L)}.exceptionOrNull() is BackupProblem)
        val priorOpens=copies
        check(runCatching{make(true,EncryptedBackup.MAX_AUDIO+1)}.exceptionOrNull() is BackupProblem&&copies==priorOpens)
        println("PASS wrong passwords, header/nonce/tag tamper, frame swaps, missing final tag, trailing bytes and invalid audio length rejected")
        val path=File(folder,"synthetic.txb").apply{writeBytes(first)}
        val expected=EncryptedBackup.receipt(path.inputStream())
        class MemoryTarget(private val mode:String=""):EncryptedBackup.Destination{
            val data=ByteArrayOutputStream()
            var opened=false
            override fun openForWrite():OutputStream{
                if(mode=="deny")throw SecurityException()
                opened=true
                return if(mode=="broken")object:OutputStream(){
                    override fun write(b:Int){throw IOException("test provider write refused")}
                }else data
            }
            override fun openForVerification():InputStream {
                if(mode=="no-read")throw IOException("test provider cannot read")
                val blob=data.toByteArray()
                if(mode=="bad-read"&&blob.isNotEmpty())blob[0]=0
                return blob.inputStream()
            }
        }
        val valid=MemoryTarget()
        val checked=EncryptedBackup.deliver(path,expected,valid)
        check(checked.bytes==expected.bytes&&checked.sha256.contentEquals(expected.sha256)&&valid.data.toByteArray().contentEquals(first))
        for(mode in listOf("deny","broken","no-read","bad-read")){
            check(runCatching{EncryptedBackup.deliver(path,expected,MemoryTarget(mode))}.exceptionOrNull() is BackupProblem)
        }
        val noWrite=MemoryTarget()
        check(runCatching{EncryptedBackup.deliver(path,expected.copy(bytes=expected.bytes+1),noWrite)}.exceptionOrNull() is BackupProblem)
        check(!noWrite.opened)
        println("PASS destination adapter rejects refusal, write errors, no readback, mismatch and modified staging")
        val good=File(folder,"restored")
        val restored=BackupRestoreCli.restore(path,good,pass)
        check(restored.audioBytes==audio.size.toLong()&&File(good,"recording.wav").readBytes().contentEquals(audio))
        check(File(good,"transcript.json").readText()==doc)
        check(runCatching{BackupRestoreCli.restore(path,good,pass)}.exceptionOrNull() is BackupProblem)
        val damaged=File(folder,"damaged.txb").apply{writeBytes(first.copyOf(first.size-20))}
        val rejected=File(folder,"must-not-exist")
        check(runCatching{BackupRestoreCli.restore(damaged,rejected,pass)}.isFailure)
        check(!rejected.exists()&&folder.listFiles()!!.none{it.name.startsWith(".tingxu-restore-")})
        println("PASS restore writes a new directory after full authentication; wrong/partial input never leaves plaintext result")
        pass.fill('\u0000');wrong.fill('\u0000')
    }
}

