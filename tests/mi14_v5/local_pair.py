"""Local-only comparison of explicitly supplied, authorized audio. Does not search directories."""
import argparse,json,os,subprocess,tempfile,sys,csv
from pathlib import Path
p=argparse.ArgumentParser()
p.add_argument('--telephone',type=Path)
p.add_argument('--wechat',type=Path)
p.add_argument('--output',required=True,type=Path)
args=p.parse_args()
if not (args.telephone or args.wechat):p.error('Supply explicitly authorized audio')
os.umask(0o077)
args.output.mkdir(mode=0o700,parents=True,exist_ok=False)
root=Path(__file__).resolve().parents[2]
for name,f in [('telephone',args.telephone),('wechat',args.wechat)]:
 if not f:continue
 source=f.resolve(strict=True)
 if not source.is_file():raise ValueError('Local file required')
 ch=int(subprocess.check_output(['ffprobe','-v','error','-select_streams','a:0','-show_entries','stream=channels','-of','csv=p=0',source]))
 if ch not in (1,2):raise ValueError('Expected mono or stereo')
 with tempfile.TemporaryDirectory() as td:
  pcm=Path(td)/'audio.pcm'
  subprocess.run(['ffmpeg','-nostdin','-v','error','-i',source,'-map','0:a:0','-ar','16000','-ac',str(ch),'-f','s16le',pcm],check=True)
  results=[]
  for ver,exe in [('023','tingxu023'),('024','tingxu')]:
   b=subprocess.check_output([root/'build'/exe,root/'models',pcm,str(ch),'2' if name=='telephone' else '0','0'])
   (args.output/(name+ver+'.json')).write_bytes(b)
   results.append(json.loads(b))
  before,after=results
  assert before['durationMs']==after['durationMs']
  def label(i):return '待核对' if i<0 else chr(65+i)
  def body(d,l,r):
   items=[]
   for t,s,w in d['tokens']:
    if l<=t<r:
     if not items or items[-1][0]!=s:items.append([s,''])
     items[-1][1]+=w
   return ' / '.join(label(s)+' '+w for s,w in items)
  ranges=set()
  for d in results:
   for l,r,_ in d['review']+d['overlap']:ranges.add((max(0,l-500),min(d['durationMs'],r+500)))
   for t in d['turns']:
    if t['end']-t['start']<2000:ranges.add((max(0,t['start']-500),min(d['durationMs'],t['end']+500)))
  for l in range(0,before['durationMs'],5000):
   r=min(before['durationMs'],l+5000)
   if body(before,l,r)!=body(after,l,r):ranges.add((l,r))
  with (args.output/(name+'-对照.tsv')).open('x',encoding='utf-8-sig',newline='') as out:
   writer=csv.writer(out,delimiter='\t')
   writer.writerow(['起点ms','终点ms','023逐段原文','024逐段原文','人工逐字稿','人工角色','错字前/后','漏句前/后','错归前/后'])
   for l,r in sorted(ranges):writer.writerow([l,r,body(before,l,r),body(after,l,r),'','','','',''])
  print(name,'turns',len(before['turns']),len(after['turns']),'review clips',len(ranges),'manual labels required')
