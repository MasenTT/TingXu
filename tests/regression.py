"""All data synthesized from the public Mandarin example. No personal recordings."""
from pathlib import Path
from tempfile import TemporaryDirectory
from subprocess import run,PIPE
import json,struct
def infer(p,ch=1,k=1,mode=0,fail=False):
    a=run(['build/tingxu','models',str(p),str(ch),str(k),str(mode)],stdout=PIPE,stderr=PIPE)
    if fail:
        assert a.returncode==1,a.stderr
        return
    assert a.returncode==0,a.stderr
    d=json.loads(a.stdout)
    if d['route']=='separate':
        texts=[''.join(t[2] for t in d['tokens'] if t[1]==i) for i in range(2)]
        assert [r['text'] for r in d['rawTracks']]==texts
        assert d['raw']=='\n'.join(filter(None,texts))
    else:assert d['raw']==''.join(t[2] for t in d['tokens'])
    assert all(0<=t[0]<d['durationMs'] for t in d['tokens'])
    assert [t[0] for t in d['tokens']]==sorted(t[0] for t in d['tokens'])
    assert all(0<=t['start']<t['end']<=d['durationMs'] for t in d['turns'])
    return d
with TemporaryDirectory() as work:
    src=Path(work)/'clip.pcm'
    run(['ffmpeg','-v','error','-i','tests/zh.wav','-ac','1','-ar','16000','-f','s16le',str(src)],check=True)
    raw=src.read_bytes()
    ref='开放时间早上九点至下午五点'
    d=infer(src)
    assert d['raw']==ref and [t['text'] for t in d['turns']]==[ref+'。']
    print('Mandarin sentence OK',flush=True)
    src.write_bytes((raw+bytes(32000))*5)
    assert infer(src)['raw']==ref*5
    print('5 repeats and overlap stitching OK',flush=True)
    src.write_bytes(bytes(32000*5))
    assert not infer(src,k=0)['raw']
    print('silence OK',flush=True)
    samples=struct.unpack('<%dh'%(len(raw)//2),raw)
    for label,fn in [('duplicate',lambda x:(x,x)),('inverted',lambda x:(x,min(32767,-x))),('one-sided',lambda x:(0,x))]:
        src.write_bytes(b''.join(struct.pack('<hh',*fn(x)) for x in samples))
        d=infer(src,2)
        assert d['route'] in ('left','right') and d['raw']==ref,(label,d['raw'])
        print(label,'OK',flush=True)
    src.write_bytes(b''.join(struct.pack('<hh',x,0) for x in samples)+bytes(32000)+b''.join(struct.pack('<hh',0,x) for x in samples))
    d=infer(src,2,2)
    assert d['route']=='separate' and {x['speaker'] for x in d['turns']}=={0,1}
    assert all('时间早上' in x['text'] for x in d['turns'])
    print('independent stereo A/B OK',flush=True)
    with src.open('wb') as f:
        f.write(raw);f.seek(3600*32000-len(raw));f.write(raw)
    d=infer(src)
    assert d['durationMs']==3600000 and d['raw']==ref*2 and d['turns'][-1]['start']>3594000
    print('60-minute sparse input OK',flush=True)
    src.write_bytes(b'')
    infer(src,fail=True)
    src.write_bytes(bytes(125))
    infer(src,fail=True)
    infer(src,3,fail=True)
    infer(src,1,99,fail=True)
    print('invalid PCM and parameters rejected',flush=True)
