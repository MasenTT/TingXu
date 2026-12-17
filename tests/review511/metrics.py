"""Aggregate only synthetic ASR and UI benchmark results."""
from pathlib import Path
import sys,re,json,math,statistics as stats
P=Path(sys.argv[1])
F=P/'references' if (P/'references').is_dir() else Path('build/fixtures')
def record(version,kind,tag):
    raw=(P/f'{kind}{version}.log').read_text()
    assert 'QA PASS '+kind in raw
    lines=[v.split(' '+tag+' ',1)[1] for v in raw.splitlines() if v.startswith(f'QA {version} {tag} ')]
    return [json.loads(v) for v in lines] if tag!='UI' else [{k:int(n) for k,n in re.findall(r'(\w+)=(\d+)',v)} for v in lines]
def summary(seq):
    n=len(seq)
    return {'n':n,'median':round(stats.median(seq),3),'p95':round(sorted(seq)[math.ceil(.95*n)-1],3),'min':round(min(seq),3),'max':round(max(seq),3)}
def norm(t):
    return ''.join(re.findall(r'[\u4e00-\u9fff0-9a-z]',t.lower()))
def distance(ref,hyp):
    prev=list(range(len(hyp)+1))
    for i,a in enumerate(ref):
        row=[i+1]
        for j,b in enumerate(hyp):
            row.append(min(prev[j+1]+1,row[-1]+1,prev[j]+int(a!=b)))
        prev=row
    return prev[-1]
def score(row):
    # Utts never overlap. Bin token midpoints by closest known utterance
    # times, without looking at the expected words. Also score chronological
    # CER globally so that assignment or segmentation cannot hide errors.
    ref=json.loads((F/(row['key']+'.json')).read_text())
    words=row['words']
    assert words==sorted(words,key=lambda v:v[0])
    refs=[norm(r['text']) for r in ref]
    hyp=norm(''.join(w[2] for w in words))
    bins=[[] for _ in ref]
    for ms,s,t in words:
        i=min(range(len(ref)),key=lambda j:max(ref[j]['start']-ms,0,ms-ref[j]['end']))
        if norm(t):bins[i].append((s,norm(t)))
    missed=0;correct=0;wrong=0;unclear=0;errors=[];byref=[];ncorrect=0;nwords=0
    for seg,units in zip(ref,bins):
        byref.append(len(units))
        errors.append(distance(norm(seg['text']),''.join(u[1] for u in units)))
        if not units:missed+=1;continue
        good=sum(len(t) for s,t in units if s==seg['speaker'])
        total=sum(len(t) for s,t in units)
        ncorrect+=good;nwords+=total
        if 2*good>total:correct+=1
        elif any(2*sum(len(u) for ss,u in units if ss==s)>total for s,t in units if s>=0):wrong+=1
        else:unclear+=1
    full=''.join(refs)
    assert correct+missed+wrong+unclear==len(ref)
    return dict(ref=len(full),edits=distance(full,hyp),utterances=len(ref),missing=missed,
        correct_speaker=correct,wrong_speaker=wrong,unknown_or_tied=unclear,
        output_characters=nwords,assigned_correctly=ncorrect,per_sentence_edits=errors,tokens_by_sentence=byref)
def aggregate(rows):
    out={k:sum(s[k] for s in rows) for k in ('ref','edits','utterances','missing','correct_speaker','wrong_speaker','unknown_or_tied','output_characters','assigned_correctly')}
    out['cer_pct']=round(out['edits']*100/out['ref'],2)
    return out
allout={}
for version in (510,511):
    obj={}
    ui=record(version,'ui','UI')
    assert len(ui)==13
    obj['ui_ms']={k:summary([r[k]/1000 for r in ui[1:]]) for k in ['firstUs','searchUs','deepUs']}
    obj['card_count']=max(r['cards'] for r in ui[1:])
    obj['synth']={}
    syn=record(version,'synthetic','SYN')
    assert len(syn)==27
    for r in syn:
        if r['round']!=1:continue
        name=r['key']
        group=[q for q in syn if q['key']==name]
        assert len(group)==3 and all(q['repeatSame'] for q in group)
        obj['synth'][name]=dict(score(r),ms=r['ms'],route=r['route'],recovered=r.get('quietRecovered',False),elapsed=summary([q['costMs'] for q in group]))
    for subset,fn in [('all',lambda k:True),('standard',lambda k:not k.endswith('-quiet')),('stress',lambda k:k.endswith('-quiet'))]:
        sub={k:v for k,v in obj['synth'].items() if fn(k)}
        res=aggregate(list(sub.values()))
        res['elapsed']=summary([r['costMs'] for r in syn if fn(r['key'])])
        res['total_median_ms']=sum(r['elapsed']['median'] for r in sub.values())
        res['reused']=sum(r.get('modelReused',False) for r in syn if fn(r['key']))
        obj[subset]=res
    allout[str(version)]=obj
    print(version)
    for k in ('ui_ms','card_count','all','standard','stress'):
        print(k,obj[k])
    for k,s in obj['synth'].items():print(k,s['edits'],'/',s['ref'],'ms',s['elapsed']['median'],'missing',s['missing'],'correct',s['correct_speaker'])
(P/'metrics.json').write_text(json.dumps(allout,indent=2,ensure_ascii=False))
assert allout['511']['stress']['missing']==0
assert allout['511']['standard']['edits']<=allout['510']['standard']['edits']
assert allout['511']['card_count']<=24
