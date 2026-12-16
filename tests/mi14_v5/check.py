"""Read back emitted engine JSON files and use the actual JVM TXT formatter.
Usage from project root: python3 tests/mi14_v4/check.py workdir [long]
The input directory contains stem.json, old-dual-mono.json, old-stereo-known.json
and optionally long10.json, long60.json, reference10.txt and reference60.txt.
"""
from pathlib import Path
import sys,json,subprocess,re
root=Path(sys.argv[1])
cp=f"{root}:build/android/app.jar:{Path.home()}/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar"
def load(n):return json.loads((root/(n+'.json')).read_text())
def norm(s):return ''.join(re.findall(r'[\u4e00-\u9fff0-9A-Za-z]',s))
def edit(a,b):
    masks={}
    for i,c in enumerate(a):masks[c]=masks.get(c,0)|(1<<i)
    n=len(a);score=n;mask=(1<<n)-1;top=1<<(n-1);pv=mask;mv=0
    for c in b:
        e=masks.get(c,0);x=e|mv;h=(((e&pv)+pv)^pv)|e
        hp=mv|~(h|pv);hn=pv&h
        score+=bool(hp&top)-bool(hn&top)
        hp=(hp<<1)|1;hn<<=1
        pv=(hn|~(x|hp))&mask;mv=(hp&x)&mask
    return score
def check(n):
    d=load(n);ts=d['turns'];tokens=d['tokens'];dur=d['durationMs']
    assert ts and all(0<=t['start']<t['end']<=dur for t in ts)
    assert all(0<=t[0]<dur for t in tokens)
    assert ts==sorted(ts,key=lambda t:t['start']) and tokens==sorted(tokens,key=lambda t:t[0])
    lines=[f"{t['start']}\t{t['speaker']}\t{t['text']}" for t in ts]
    if d['speakerImbalance']:lines.append('imbalance')
    for a,b,_ in d['review']:lines.append(f"{a}\t{b}")
    out=subprocess.check_output(['java','-cp',cp,'TextProbe'],input=('\n'.join(lines)+'\n').encode())
    f=root/(n+'.txt');f.write_bytes(out)
    txt=f.read_text()
    for i,t in enumerate(ts):
        t0=t['start']//1000
        label='待确认' if t['speaker']<0 else '说话人 '+chr(65+t['speaker'])
        assert txt.split('\n\n')[i]==f"{t0//60:02d}:{t0%60:02d}  {label}\n{t['text']}"
    if d['route']=='separate':
        tracks=[''.join(z[2] for z in tokens if z[1]==i) for i in (0,1)]
        assert d['raw']=='\n'.join(tracks)
        assert d['rawTracks']==[dict(speaker=i,channel=i,text=t) for i,t in enumerate(tracks)]
    else:assert d['raw']==''.join(z[2] for z in tokens)
    if n in ('mandarin','mono'):assert len(ts)==1 and ts[0]['text']==d['raw']+'。'=='开放时间早上九点至下午五点。'
    if n=='dual-mono':
        old=load('old-'+n)
        assert old['turns'][0]['text'].endswith('来取。')
        assert ts[0]['text'].endswith('周三下午来取。') and ts[1]['text'].startswith('请把')
        assert [t['speaker'] for t in ts]==[0,1,0,1] and d['review']
        assert [t[:2] for t in tokens]==[t[:2] for t in old['tokens']]
        assert '雨伞' in d['raw'] and '值班' in d['raw']
        assert [t[2] for t,u in zip(tokens,old['tokens']) if t!=u]==['雨','班']
    if n=='stereo-known':
        old=load('old-'+n)
        assert old['turns']==ts and old['tokens']==tokens and old['raw']==d['raw']
        assert tracks==['蓝色的笔记本放在书架上周三下午来取','请把红色的雨伞带到车站星期五上午见']
    if n=='group':assert len(ts)==8 and len({t['speaker'] for t in ts})==4
    if n.startswith('long'):
        mins=int(n[4:]);ref=norm((root/f'reference{mins}.txt').read_text());hyp=norm(d['raw'])
        assert dur==mins*60000 and hyp==norm(''.join(t['text'] for t in ts))
        assert len(ref)=={10:2112,60:12992}[mins]
        for offset,key in [(0,'春天到了'),(dur//2,'中间检查'),(dur-6000,'图书馆门口见')]:
            assert any(abs(t['start']-offset)<1500 and key in t['text'] for t in ts)
        err=edit(ref,hyp);count=hyp.count('今天的天气很好')
        print(n, 'edits',err,'/',len(ref),'markers',count,'lastMs',ts[-1]['end'])
        assert count=={10:32,60:202}[mins] and err<={10:0,60:3}[mins]
    print('PASS',n,dur,'ms',len(ts),'turns JSON + TXT')
for n in (['long10','long60'] if 'long' in sys.argv else ['dual-mono','stereo-known','mandarin','mono','stereo','overlap','group']):check(n)
