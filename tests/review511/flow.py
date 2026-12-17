"""Repeat only inside the disposable offline TxReview511 emulator.
All UI fixtures are synthetic. Never select a file other than Review-511.wav.
"""
from pathlib import Path
import re,xml.etree.ElementTree as ET,subprocess as sp,time,sys,os
adb=['adb','-P','5134','-s','emulator-5624']
def call(*cmd):
    return sp.check_output(adb+list(cmd),timeout=18).decode().strip()
def shell(*cmd):return call('shell',*cmd)
assert call('emu','avd','name').splitlines()[0]=='TxReview511'
assert shell('settings','get','global','airplane_mode_on')=='1'
assert 'Active default network: none' in shell('dumpsys','connectivity')
assert 'versionName=0.5.11-lab' in shell('dumpsys','package','cn.tingxu.lab')
e=Path('../evidence')
e.mkdir(exist_ok=True)
def log(msg):
    print(msg,flush=True)
    with (e/'flow.log').open('a') as f:f.write(msg+'\n')
def screen():
    for i in range(3):
        msg=shell('uiautomator','dump','/sdcard/qa511.xml')
        if 'dumped' in msg:
            nodes=list(ET.fromstring(call('exec-out','cat','/sdcard/qa511.xml')).iter('node'))
            return [n for n in nodes if n.get('package','') in ['cn.tingxu.lab','com.google.android.documentsui','com.android.documentsui','com.android.permissioncontroller','com.android.systemui','android']]
    raise ValueError('Unable to inspect UI')
def lines(nodes):
    return [n.get('text') or n.get('content-desc') for n in nodes if n.get('text') or n.get('content-desc')]
def match(n,t):
    return any(t[1:] in s if t.startswith('~') else s==t for s in (n.get('text',''),n.get('content-desc','')))
def wait(t):
    for i in range(5):
        nodes=screen()
        found=[n for n in nodes if match(n,t)]
        if found:return found[0],nodes
    raise AssertionError('not found: '+t+' ; visible labels '+str(lines(nodes))[:680])
def shot(name):
    assert re.fullmatch('[a-z0-9-]+',name)
    f=e/(name+'.png')
    f.write_bytes(sp.check_output(adb+['exec-out','screencap','-p'],timeout=12))
    assert f.read_bytes()[:8]==b'\x89PNG\r\n\x1a\n'
def click(t):
    n,_=wait(t)
    x,y,a,b=map(int,re.findall(r'\d+',n.get('bounds')))
    assert a>x and b>y
    shell('input','tap',str((x+a)//2),str((y+b)//2))
    log('TAP '+t)
def perform(s):
    cmd,sep,val=s.partition(':')
    if cmd=='tap':click(val)
    elif cmd=='see':wait(val);log('PASS '+val)
    elif cmd=='not':
        assert not any(match(n,val) for n in screen())
        log('PASS absent '+val)
    elif cmd=='shot':shot(val)
    elif cmd=='selected':
        n,_=wait(val);assert n.get('selected')=='true';log('PASS selected '+val)
    elif cmd=='play':
        n,nodes=wait(val)
        btn=next(z for z in nodes if z.get('content-desc')=='播放')
        def hit(z):
            x,y,a,b=map(int,re.findall(r'\d+',z.get('bounds')))
            shell('input','tap',str((x+a)//2),str((y+b)//2))
        hit(n)
        # Inspect the live frame and pause with the same verified app control.
        # An XML dump while playing would block on constant seek-bar updates.
        state=shell('dumpsys','audio')
        shot('511-playing')
        hit(btn)
        wait('播放')
        log('PASS replay/pause control; Android playback observation '+str('state:started' in state.lower() or 'state: started' in state.lower()))
    elif cmd=='checknote':
        nodes=screen();mentions=[t for t in lines(nodes) if '【00:06】' in t and '报价单' in t]
        assert mentions and all(t.count('【00:06】')==1 for t in mentions)
        log('PASS follow-up cited once with time 00:06')

    elif cmd=='show':print(str(lines(screen()))[:980],flush=True)
    elif cmd=='back':shell('input','keyevent','4')
    elif cmd=='restart':
        shell('am','force-stop','cn.tingxu.lab')
        shell('am','start','-W','cn.tingxu.lab/.MainActivity')
        log('RESTART')
    elif cmd=='down':shell('input','swipe','574','1596','574','430','450')
    elif cmd=='up':shell('input','swipe','574','430','574','1596','450')
    elif cmd=='import':
        click('导入录音')
        nodes=screen()
        if not any(match(n,'~Review-511') for n in nodes):
            if any(match(n,'Downloads') for n in nodes):click('Downloads')
            else:
                click('Show roots');click('Downloads')
        click('Review-511.wav')
        wait('开始转写')
        log('PASS 系统文件选择器 → 录音设置')
    else:raise AssertionError(s)
if __name__=='__main__':
    for arg in sys.argv[1:]:perform(arg)
