"""Dot invokes from Mac after locking the isolated phone. No app launch or forced jobs."""
import os,sys,subprocess as sp,time,pathlib,re
os.chdir(pathlib.Path(__file__).resolve().parent)
os.umask(0o077)
adb=os.environ.get('ADB',os.path.expanduser('~/Library/Android/sdk/platform-tools/adb'))
def run(*args):
    return sp.check_output([adb,*args],text=True,timeout=20,stderr=sp.STDOUT).strip()
def shell(cmd):
    return run('shell',cmd)
def require(flag,msg):
    if not flag:raise SystemExit(msg+'，本轮不可判通过')
def check_state(mode):
    data=shell("date +%s; dumpsys power | grep 'mWakefulness='; dumpsys window policy | grep 'mInputRestricted='; dumpsys activity services cn.tingxu.lab | grep 'foregroundId=4320'; cmd jobscheduler get-job-state cn.tingxu.lab 4319 2>&1; dumpsys package cn.tingxu.lab | grep 'User 0:' | grep -o 'stopped=[a-z]*'; true")
    print(data,flush=True)
    require('mInputRestricted=true' in data and re.search('mWakefulness=(Dozing|Asleep)',data),'锁屏未确认')
    require(('foregroundId=4320' in data)==(mode=='a'),'持续扫描模式与本轮不符')
    return data
def observe(mode):
    require(mode in ['a','b'],'参数 a 持续 / b 普通 / return 收尾')
    start=shell("date '+%m-%d %H:%M:%S.000'")
    first=check_state(mode)
    if mode=='b':require(re.search('waiting|ready|active|pending',first),'起测前 4319 未登记')
    key=mode+'-'+shell('date +%s')
    path='/sdcard/000-TingXu-Accept-051/recorder/tx051-'+key+'.wav'
    print('START',start,key,flush=True)
    t=time.monotonic()
    while time.monotonic()-t<76:
        time.sleep(min(20,max(0,76-(time.monotonic()-t))))
        check_state(mode)
    require(shell('test -d '+str(pathlib.PurePosixPath(path).parent)+' && test ! -e '+path+' && echo safe')=='safe','目录或样本异常')
    print(run('push','fixtures/mandarin.wav',path),flush=True)
    pushed=time.monotonic()
    print('PUSHED',key,shell('date +%s'),flush=True)
    prior=0
    seen=set()
    while True:
        elapsed=time.monotonic()-pushed
        require(elapsed-prior<65,'观察出现空档')
        prior=elapsed
        print('ELAPSED',round(elapsed,2),flush=True)
        check_state(mode)
        for row in run('logcat','-d','-T',start,'-s','TXScan:I').splitlines():
            if 'TXScan' in row and row not in seen:
                seen.add(row);print(row,flush=True)
        if elapsed>=1200:break
        time.sleep(min(25,max(0,1201-elapsed)))
    print('OBSERVED',key,'投放后满 20 分钟，仍须核对同一 ID 的锁屏完成事件及重开时间。')
if __name__=='__main__':
    require(shell('getprop ro.product.device')=='houji','设备不匹配')
    require('versionName=0.5.1-lab' in shell('dumpsys package cn.tingxu.lab | grep versionName'),'版本不匹配')
    mode=sys.argv[1] if len(sys.argv)==2 else ''
    if mode=='return':
        for args,pattern in [(('-s','TXScan:I'),'TXScan'),(('-b','events','-s','am_kill:I'),'cn.tingxu.lab')]:
            for row in run('logcat','-d',*args).splitlines():
                if pattern in row:print(row)
    else:observe(mode)
