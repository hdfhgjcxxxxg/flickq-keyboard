import ctypes,struct,collections
from pathlib import Path
import numpy as np
L=ctypes.CDLL(str(Path(__file__).with_name('ngram.so').resolve()))
L.train.argtypes=[ctypes.c_void_p,ctypes.c_void_p,ctypes.c_uint,ctypes.c_void_p,ctypes.c_size_t,ctypes.c_void_p,ctypes.c_size_t];L.train.restype=ctypes.c_uint64
B=1<<10
def h(data):
 x=2166136261
 for b in data:x=((x^b)*16777619)&0xffffffff
 return x
for text,words in [('ヒカキンの歌。東京へ行く😀','ヒカキン の 歌 。 東京 へ 行く 😀'),('ＡＢＣ 日本語 𠮷野','ABC 日本語 𠮷野'),('あいう','あ い う'),('。！！','。 ！ ！')]:
 t=np.zeros((7,B),np.uint32);z=np.zeros(7,np.uint64);u=text.encode('utf-16le');w=words.encode()
 count=L.train(t.ctypes.data,z.ctypes.data,10,u,len(u)//2,w,len(w));ref=np.zeros_like(t);rz=np.zeros_like(z)
 for n in range(2,6):
  for i in range(len(u)//2-n+1):ref[n-2,h(u[2*i:2*(i+n)])&(B-1)]+=1;rz[n-2]+=1
 hist=[];wc=0
 for token in words.split():
  valid=any(48<=ord(c)<=57 or 65<=ord(c)<=90 or 97<=ord(c)<=122 or 0x3041<=ord(c)<=0x3096 or 0x30a1<=ord(c)<=0x30fa or 0x3400<=ord(c)<=0x9fff or 0x20000<=ord(c)<=0x3134f for c in token)
  if not valid:hist=[];continue
  wc+=1;hist.append(h(token.encode()));hist=hist[-3:]
  for n in range(1,len(hist)+1):ref[n+3,h(b''.join(struct.pack('<I',x) for x in hist[-n:]))&(B-1)]+=1;rz[n+3]+=1
 assert count==wc and np.array_equal(t,ref) and np.array_equal(z,rz)
print('PASS native word counts, punctuation boundaries, UTF-16 surrogate pairs and all seven hash tables')
