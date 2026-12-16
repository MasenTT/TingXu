"""Adapt faster-whisper Silero v6 ONNX I/O to sherpa's 16 kHz state ABI.
Preserve original ONNX nodes/initializers verbatim. Only runs at packaging.
"""
from pathlib import Path
import sys
def var(n):
 return bytes([n]) if n<128 else bytes([128+n%128])+var(n>>7)
def field(n,x):
 if isinstance(x,int): return var(n*8)+var(x)
 if isinstance(x,str):x=x.encode()
 return var(n*8+2)+var(len(x))+x
def fields(b):
 i=0
 def take():
  nonlocal i
  n=s=0
  while True:
   c=b[i];i+=1;n|=(c&127)<<s;s+=7
   if c<128:return n
 while i<len(b):
  start=i;k=take()
  if k%8==2:
   n=take();val=b[i:i+n];i+=n
  elif k%8==0:val=take()
  else:raise ValueError('unexpected wire type')
  yield k//8,val,b[start:i]
def spec(name,dims,dt=1):
 shape=b''.join(field(1,field(1,d)) for d in dims)
 return field(1,name)+field(2,field(1,field(1,dt)+field(2,shape)))
def node(op,inputs,outputs,axis=False):
 body=b''.join(field(1,x) for x in inputs)+b''.join(field(2,x) for x in outputs)+field(4,op)
 if op=='Split':body+=field(5,field(1,'num_outputs')+field(3,2)+field(20,2))
 if axis:body+=field(5,field(1,'axis')+field(3,0)+field(20,2))
 return field(1,body)
def graph(g):
 arr=list(fields(g))
 assert [next(fields(v))[1] for k,v,_ in arr if k in (11,12)]==[b'input',b'h',b'c',b'speech_probs',b'hn',b'cn']
 r=node('Split',['state'],['h','c'],True)
 r+=b''.join(raw for k,v,raw in arr if k not in (11,12))
 r+=node('Concat',['hn','cn'],['stateN'],True)+node('Identity',['speech_probs'],['output'])
 r+=field(11,spec('input',[1,576]))+field(11,spec('state',[2,1,128]))+field(11,spec('sr',[1],7))
 r+=field(12,spec('output',[1]))+field(12,spec('stateN',[2,1,128]))
 return r
src=Path(sys.argv[1]).read_bytes()
Path(sys.argv[2]).write_bytes(b''.join(field(7,graph(v)) if k==7 else raw for k,v,raw in fields(src)))
