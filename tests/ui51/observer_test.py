import contextlib,io,os,runpy,pathlib
from unittest import mock
file=pathlib.Path(__file__).resolve().with_name('observe.py')
def check(mode,interrupt):
    clock=[0.]
    pushed=[]
    def run(*args):
        if args[0]=='push':
            pushed.append(clock[0])
            assert args[-1].endswith('/tx051-'+mode+'-1797332445.wav')
        if args[0]=='shell':
            cmd=args[1]
            if 'mWakefulness' in cmd:
                if interrupt and clock[0]>120:return 'mWakefulness=Awake'
                return 'mWakefulness=Dozing mInputRestricted=true waiting '+('foregroundId=4320' if mode=='a' else '')
            if cmd=='date +%s':return '1797332445'
            if 'echo safe' in cmd:return 'safe'
        return ''
    def sleep(n):clock[0]+=n
    with mock.patch.dict(observe.__globals__,{'run':run}),mock.patch('time.sleep',sleep),mock.patch('time.monotonic',lambda:clock[0]),contextlib.redirect_stdout(io.StringIO()):
        try:observe(mode)
        except SystemExit:
            assert interrupt and pushed and clock[0]<1200
            return
    assert not interrupt and len(pushed)==1 and pushed[0]>75 and clock[0]-pushed[0]>=1200
cwd=os.getcwd()
try:
    observe=runpy.run_path(str(file))['observe']
    for mode in ['a','b']:
        for cut in [False,True]:check(mode,cut)
    print('PASS simulated clock A/B >75 s then >=1200 s and wake rejection (4 cases)')
finally:os.chdir(cwd)
