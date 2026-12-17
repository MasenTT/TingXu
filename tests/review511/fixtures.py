"""Deterministic assembly of synthetic utterances. No customer audio or network."""
import pathlib, re, json, subprocess as sp, array, wave, sys, shutil
D=pathlib.Path('build/fixtures')
D.mkdir(parents=True,exist_ok=True)
voices=['Tingting','Reed (Chinese (China mainland))','Flo (Chinese (China mainland))','Eddy (Chinese (China mainland))']
scripts=[
  ['请把项目报价单发给我。','好的，我明天下午三点之前发给你。','还有一件事，请确认合同的付款时间。','合同还没有签，先不要付款。','那就下周一上午再联系。','没问题，我会提前准备好材料。'],
  ['麻烦你把数据同步的问题查一下。','今天下班前我会回复。','另外，服务器的磁盘空间够用吗？','目前还剩两百多个小时的录音空间。','好的，下周三请把验收报告交给我。','我明天就安排测试。'],
  ['这次我们需要采购三台路由器。','需求清单已经发到你的邮箱了。','收到。','我会在周五之前把预算发给你。','如果价格合适就安排试用。','先不要下单，等我确认。']
]
def wav(text,voice,rate,key):
    dest=D/(key+'.aiff')
    sp.run(['say','-r',str(rate),'-v',voice,'-o',str(dest),text],check=True,stdout=sp.DEVNULL)
    x=array.array('h',sp.check_output(['ffmpeg','-nostdin','-v','error','-i',str(dest),'-ar','16000','-ac','1','-f','s16le','-']))
    active=[i for i,a in enumerate(x) if abs(a)>320]
    assert active
    return x[max(active[0]-1600,0):active[-1]+1601]
def render(name,lines,aud,stereo,relative=1,noise=0,pauses=0,head=0):
    import random
    rnd=random.Random(9821)
    pos=680+head
    ref=[]
    channels=1+int(stereo)
    data=array.array('h',[0])*(pos*16*channels)
    for i,(text,clip) in enumerate(zip(lines,aud)):
        speaker=i%2
        start=len(data)//channels//16
        scale=relative if speaker==1 else 1
        for sample in clip:
            for ch in range(channels):
                value=round(sample*scale) if (ch==speaker or not stereo) else 0
                data.append(min(32767,max(-32768,value+(rnd.randrange(-noise,noise+1) if noise else 0))))
        end=len(data)//channels//16
        ref.append({'start':start,'end':end,'speaker':speaker,'text':text})
        data.extend(array.array('h',[0])*((650+pauses)*16*channels))
    with wave.open(str(D/(name+'.wav')),'wb') as w:
        w.setparams((channels,2,16000,0,'NONE','not compressed'));w.writeframes(data.tobytes())
    (D/(name+'.pcm')).write_bytes(data.tobytes())
    (D/(name+'.json')).write_text(json.dumps(ref,ensure_ascii=False,indent=2))
    print(name,'channels',channels,'durationMs',len(data)//channels//16,flush=True)
for j,texts in enumerate(scripts):
    aud=[wav(t,voices[(j+i%2)%len(voices)],170+j*11,str(j)+'-'+str(i)) for i,t in enumerate(texts)]
    if j==0:
        render('quote-mono',texts,aud,False)
        render('quote-stereo',texts,aud,True)
        render('quote-quiet',texts,aud,True,.019,noise=2)
        render('quote-pauses',texts,aud,True,pauses=5500,head=2000)
    elif j==1:
        render('accept-mono',texts,aud,False)
        render('accept-quiet',texts,aud,True,.025,noise=4)
    else:
        render('order-mono',texts,aud,False)
        render('order-stereo',texts,aud,True)
        render('order-quiet',texts,aud,True,.013,noise=3)
shutil.copy2(D/'quote-quiet.wav',D/'Review-511.wav')
