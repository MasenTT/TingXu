import onnxruntime as ort,sys,numpy as np
old,new=[ort.InferenceSession(p) for p in [sys.argv[1],'models/vad.onnx']]
st=np.zeros((2,1,128),np.float32)
for i in range(20):
 x=np.random.default_rng(i).normal(0,.04,(1,576)).astype('float32')
 v,h,c=old.run(None,dict(input=x,h=st[:1],c=st[1:]))
 p,st=new.run(None,dict(input=x,state=st,sr=np.array([16000],np.int64)))
 assert np.allclose(v,p) and np.allclose(st,np.concatenate((h,c)))
print('VAD parity 20/20')
