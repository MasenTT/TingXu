"""Acoustic guard regressions for the quiet-lane probe. No private data."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess as sp, json, array, random
D=Path('build/fixtures')
with TemporaryDirectory() as tmp:
    f=Path(tmp)/'guard.pcm'
    def evaluate(left,right,people=0,mode=0):
        a=array.array('h',[0])*(2*len(left));a[::2]=left;a[1::2]=right
        f.write_bytes(a.tobytes())
        return json.loads(sp.check_output(['build/tingxu','models',str(f),'2',str(people),str(mode)],stderr=sp.DEVNULL))
    x=array.array('h',(D/'quote-quiet.pcm').read_bytes())
    a,b=x[0::2],x[1::2]
    for rev in (False,True):
        d=evaluate(b if rev else a,a if rev else b)
        assert d['route']=='separate' and d['quietLaneRecovered']
        assert d['rawTracks'][0]['channel']==int(rev)
        assert len(d['turns'])==6 and [t['speaker'] for t in d['turns']]==[0,1,0,1,0,1]
    print('PASS auto routing both orientations; first speaker stays A when the right side speaks first')
    assert not evaluate(a,b,1)['quietLaneRecovered']
    assert not evaluate(a,b,2,1)['quietLaneRecovered']
    assert not evaluate(a,b,2,2)['quietLaneRecovered']
    print('PASS manual single speaker, explicit split and explicit mix avoid automatic recovery')
    rnd=random.Random(1234)
    # Quiet but persistent noise after the main speech. Energy alone would split.
    n=len(a)
    weak=array.array('h',(rnd.randint(-90,90) if n//6<i<n//3 else 0 for i in range(n)))
    noise=evaluate(a,weak)
    assert not noise['quietLaneRecovered'] and noise['route']!='separate'
    print('PASS unvoiced low-level noise stays out of the transcript as a separate track')
    delay=200*16
    echo=array.array('h',[0])*delay+array.array('h',(int(k*.018) for k in a[:-delay]))
    assert not evaluate(a,echo)['quietLaneRecovered']
    print('PASS delayed 200 ms low-level bleed is not treated as independent speech')

