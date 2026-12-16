#!/usr/bin/env python3
"""Offline CLI for reproducible testing on an ARM64 Mac. No network access."""
import os,argparse,subprocess,tempfile,json
from pathlib import Path
root=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser()
p.add_argument('input',type=Path)
p.add_argument('output',type=Path,help='new UTF-8 JSON path')
p.add_argument('--people',type=int,default=0,choices=range(9))
p.add_argument('--channels',choices=['auto','separate','mix'],default='auto')
p.add_argument('--models',type=Path,default=root/'models')
a=p.parse_args()
os.umask(0o077)
if not a.input.is_file() or a.output.exists():p.error('Input required, output must not already exist')
def command(*args):
 return subprocess.check_output([str(x) for x in args])
ch=int(command('ffprobe','-loglevel','error','-select_streams','a:0','-show_entries','stream=channels','-of','csv=p=0',a.input.resolve()).strip())
if ch not in [1,2] or a.channels=='separate' and ch!=2:p.error('Invalid channels')
with tempfile.TemporaryDirectory() as td:
 raw=Path(td)/'audio.pcm'
 command('ffmpeg','-nostdin','-v','error','-i',a.input.resolve(),'-map','0:a:0','-ac',ch,'-ar',16000,'-f','s16le',raw)
 res=json.loads(command(root/'build/tingxu',a.models,raw,ch,a.people,['auto','separate','mix'].index(a.channels)))
 with a.output.open('x',encoding='utf8') as f:json.dump(res,f,ensure_ascii=False,indent=1)
 print('ms:',res['durationMs'],'mode:',res['route'],'turns:',len(res['turns']),'review:',len(res['review']))
