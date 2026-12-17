package cn.tingxu.lab

import java.io.DataInputStream
import java.io.File
import java.nio.file.Files

object BackgroundRecoveryTest {
    @JvmStatic fun main(args:Array<String>) {
        val root=Files.createTempDirectory("tx-bg57").toFile()
        try{
            sessions(root)
            evidence()
            catalog(File(root,"catalog"))
        }finally{root.deleteRecursively()}
    }
    private fun sessions(root:File){
        val file=File(root,"checkpoint")
        val original=SessionLease("night-1","process-a",123,1000,3600)
        var cp=SessionCheckpoint(file)
        cp.begin(original)
        check(cp.state.active==original)
        check(runCatching{cp.begin(original)}.isFailure)
        check(cp.recover("process-a",2000){error("Session still belongs to active process")}==null)
        check(!cp.finish("stale-id"))
        cp=SessionCheckpoint(file)
        check(cp.state.active==original)
        val interrupted=cp.recover("process-b",4000){previous->
            check(previous.id==original.id&&previous.pid==123)
            "synthetic process-exit reason"
        }
        check(interrupted==SessionInterruption(4000,"synthetic process-exit reason"))
        check(cp.state.active==null)
        cp=SessionCheckpoint(file)
        check(cp.state.interruption==interrupted&&cp.state.active==null)
        check(cp.recover("process-c",4100){error("Must not replay or start a new session")}==null)
        check(cp.state.interruption==interrupted)
        println("PASS a killed continuous session survives until one explicit interruption report; never resumes itself")
        val next=SessionLease("night-2","process-c",124,4200,4800)
        cp.begin(next)
        check(cp.state.interruption==null)
        check(!cp.finish(original.id)&&cp.finish(next.id))
        check(SessionCheckpoint(file).recover("process-d",5000){error("Clean stop was durable")}==null)
        check(SessionCheckpoint(file).state.interruption==null)
        println("PASS explicit stop is durable and a stale callback cannot clear the next session")
        val earlier=File(root,"legacy")
        cp=SessionCheckpoint(earlier)
        check(cp.migrateInterruption(1001,"legacy marker")?.detected==1001L)
        cp=SessionCheckpoint(earlier)
        check(cp.migrateInterruption(1002,"not repeated")==null&&cp.state.interruption?.reason=="legacy marker")
        val corrupt=File(root,"corrupt").apply{writeText("incomplete");setLastModified(5000L)}
        cp=SessionCheckpoint(corrupt)
        check(cp.state.active==null&&cp.state.interruption?.detected==5000L)
        cp=SessionCheckpoint(corrupt)
        check(cp.state.interruption?.detected==5000L)
        println("PASS upgrade from old interruption flag and corrupt-checkpoint safe fallback")
    }
    private fun evidence(){
        val c=ExecutionPoint(ExecutionMode.CONTINUOUS,true,true,1)
        val p=c.copy(mode=ExecutionMode.PERIODIC)
        val f=c.copy(mode=ExecutionMode.FRONT,dark=false,keyguard=false)
        fun classify(begin:ExecutionPoint?,end:ExecutionPoint?,commit:ExecutionPoint,mark:RecoveryMark=RecoveryMark.NONE)=
            completionKind(mark,begin,end,commit,discovered=begin)
        check(classify(c,c,c)==CompletionKind.LOCKED_CONTINUOUS)
        check(classify(p,p,p)==CompletionKind.LOCKED_PERIODIC)
        check(classify(f,f,f)==CompletionKind.NORMAL)
        val untracked=c.copy(stable=false)
        val noKey=c.copy(keyguard=false)
        check(classify(untracked,untracked,untracked)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(noKey,noKey,noKey)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(c,c,c.copy(revision=2))==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(c,p,p)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(f,c,c)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(c,f,c)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(c,c,f)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(null,null,c)==CompletionKind.SCREEN_UNVERIFIED)
        check(classify(c,c,c,RecoveryMark.CONTINUE)==CompletionKind.RECOVERED_BACKGROUND)
        check(classify(f,f,f,RecoveryMark.REOPEN)==CompletionKind.REOPENED)
        println("PASS three locked observations in one mode and uninterrupted window; no screen-only, cross-mode or replay credit")
        check(automaticScanSpacing(ExecutionMode.CONTINUOUS,true,false)==18000L)
        check(automaticScanSpacing(ExecutionMode.CONTINUOUS,true,true)==6000L)
        check(automaticScanSpacing(ExecutionMode.CONTINUOUS,false,false)==6000L)
        check(automaticScanSpacing(ExecutionMode.PERIODIC,true,false)==6000L)
        check(automaticScanSpacing(ExecutionMode.FRONT,false,false)==6000L)
        println("PASS locked continuous idle cadence backs off without changing explicit/foreground or scheduled delivery")
    }
    private fun catalog(root:File){
        var db=Catalog(root)
        val source=Origin.RECORDER
        val old=AudioFile("saf/old","old.wav",32,1)
        val fresh=AudioFile("saf/fresh","fresh.wav",48,2)
        val output=AudioFile("saf/output","output.wav",80,3)
        db.configure(source,Folder("saf","sample",true,true))
        db.observe(source,listOf(old),1000,reopened=true)
        check(db.snapshot().items.single().stage==Stage.HISTORY)
        check(db.snapshot().items.single().recoveryMark==RecoveryMark.NONE)
        db.observe(source,listOf(old,fresh),2000,reopened=true)
        val observed=db.snapshot().items.single{it.file==fresh}
        check(observed.recoveryMark==RecoveryMark.REOPEN&&observed.stage==Stage.SETTLING)
        db.observe(source,listOf(old,fresh),8000)
        val first=checkNotNull(db.claim(setOf(source),now=8000))
        check(first.id==observed.id&&first.recoveryMark==RecoveryMark.REOPEN)
        db=Catalog(root)
        db.observe(source,listOf(old,fresh),9000)
        db.observe(source,listOf(old,fresh),15000)
        val resumed=checkNotNull(db.claim(setOf(source),now=15000))
        check(resumed.id==first.id&&resumed.recoveryMark==RecoveryMark.CONTINUE)
        db.finish(resumed.id,"recovered-draft")
        db.edit(resumed.id,"keep revision")
        repeat(2){
            db=Catalog(root)
            db.observe(source,listOf(old,fresh),16000L+it*6000)
            check(db.claim(setOf(source))==null&&db.read(resumed.id)=="keep revision")
            check(db.snapshot().items.count{it.file==fresh}==1)
        }
        check(db.snapshot().items.single{it.file==old}.stage==Stage.HISTORY)
        DataInputStream(File(root,"catalog-v1").inputStream()).use{check(it.readInt()==0x54583033)}
        println("PASS recovery note persists in existing 0.5.6-compatible catalog; same job and revision, no old-history promotion")
        db.observe(source,listOf(old,fresh,output),29000)
        db.observe(source,listOf(old,fresh,output),35000)
        val resultJob=checkNotNull(db.claim(setOf(source),now=35000))
        // Atomic manuscript exists, but emulate a kill before the DONE transaction.
        db.result(resultJob.id).writeText("result already present")
        db=Catalog(root)
        check(db.restoredResults==1)
        check(db.snapshot().items.single{it.id==resultJob.id}.recoveryMark==RecoveryMark.RESULT)
        check(db.read(resultJob.id)=="result already present")
        check(db.claim(setOf(source))==null)
        db=Catalog(root)
        check(db.restoredResults==0&&db.claim(setOf(source))==null)
        println("PASS finish checkpoint restores existing manuscript a single time, without rerun or locked-completion credit")
    }
}

