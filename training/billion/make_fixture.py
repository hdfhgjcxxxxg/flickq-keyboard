import ctypes,struct,json,math
from pathlib import Path
import numpy as np
r=Path(__file__).resolve().parent;lib=ctypes.CDLL(str(r/'ngram.so'));lib.train.argtypes=[ctypes.c_void_p,ctypes.c_void_p,ctypes.c_uint,ctypes.c_void_p,ctypes.c_size_t,ctypes.c_void_p,ctypes.c_size_t];lib.train.restype=ctypes.c_uint64
B=1024;t=np.zeros((7,B),np.uint32);z=np.zeros(7,np.uint64);words=0
for text,w in [('ヒカキンの歌。東京へ行く','ヒカキン の 歌 。 東京 へ 行く')]*5+[('東京の歌','東京 の 歌')]:
 u=text.encode('utf-16le');w=w.encode();words+=lib.train(t.ctypes.data,z.ctypes.data,10,u,len(u)//2,w,len(w))
p=Path('latest/tests/fixtures/native-word-lm.bin');p.parent.mkdir(exist_ok=True)
with p.open('wb') as f:
 f.write(b'FQWL1\0\0\0'+struct.pack('>iiiiqq',1,10,1,3,words,6))
 for i in range(4,7):f.write(struct.pack('>q',int(z[i])));f.write(t[i].astype('>u4').tobytes())
def h(data):
 v=2166136261
 for b in data:v=((v^b)*16777619)&0xffffffff
 return v
ids=[h(s.encode()) for s in ['ヒカキン','の','歌']];score=weight=0
for end in range(1,3):
 for n in range(1,end+2):
  k=h(b''.join(struct.pack('<I',v) for v in ids[end-n+1:end+1]))&(B-1);val=max(-3,min(3,math.log((int(t[n+3,k])+1)/(int(z[n+3])/B+1))))
  score+=n*val;weight+=n
print('fixture words',words,'expected score',score/weight)
Path('latest/tests/fixtures/native-word-score.txt').write_text(str(score/weight)+'\n')
