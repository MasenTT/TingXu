"""Compare local exported hypotheses with one human transcript, without printing text.
Usage: python3 tests/compare.py reference.txt model1.json model2.json ...
Accepts TingXu JSON or tools/baseline.py JSON. Provide the same audio/channel for every run.
"""
from pathlib import Path
import json,sys,unicodedata
def normalize(s):
    return ''.join(c for c in unicodedata.normalize('NFKC',s).casefold() if c.isalnum())
def distance(a,b):
    v=list(range(len(b)+1))
    for i,x in enumerate(a,1):
        u=[i]
        for j,y in enumerate(b,1):
            u.append(min(u[-1]+1,v[j]+1,v[j-1]+(x!=y)))
        v=u
    return v[-1]
if len(sys.argv)<3:raise SystemExit(__doc__)
ref=normalize(Path(sys.argv[1]).read_text(encoding='utf8'))
if not ref:raise SystemExit('Empty reference')
for i,f in enumerate(sys.argv[2:],1):
    data=json.loads(Path(f).read_text(encoding='utf8'))
    hypothesis=data['raw'] if isinstance(data,dict) else ''.join(seg['text'] for seg in data)
    s=normalize(hypothesis)
    edits=distance(ref,s)
    print('model',i,'reference',len(ref),'hypothesis',len(s),'edits',edits,'CER',f'{edits/len(ref):.2%}')
