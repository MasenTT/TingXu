"""Local comparison only. No downloads, output goes to the given private folder."""
from pathlib import Path
import json,sys,time
from faster_whisper import WhisperModel
root=Path(sys.argv[2])
model=WhisperModel(sys.argv[1], device="cpu", compute_type="int8",cpu_threads=4,local_files_only=True)
for item in sys.argv[3:]:
 t=time.monotonic()
 seg,_=model.transcribe(item,language="zh",beam_size=3,condition_on_previous_text=False,vad_filter=True)
 result=[dict(start=x.start,end=x.end,text=x.text) for x in seg]
 out=root/(Path(item).stem+".whisper.json")
 out.write_text(json.dumps(result,ensure_ascii=False))
 print(out.name,len(result),sum(len(r["text"]) for r in result),round(time.monotonic()-t,2),flush=True)
