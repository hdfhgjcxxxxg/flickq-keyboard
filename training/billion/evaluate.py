import json,hashlib,unicodedata,random,struct,math,sys
from pathlib import Path
import numpy as np
import pyarrow.parquet as pq
import fugashi,unidic_lite
R=Path(__file__).resolve().parent
s=json.loads((R/'progress.json').read_text());tables=np.load(R/s['checkpoint']);totals=s['totals'];B=tables.shape[1];tagger=fugashi.Tagger('-d '+unidic_lite.DICDIR+' -Owakati')
def h(data):
 x=2166136261
 for b in data:x=((x^b)*16777619)&0xffffffff
 return x&(B-1)
def tokenhash(token):
 x=2166136261
 for b in token.encode():x=((x^b)*16777619)&0xffffffff
 return struct.pack('<I',x)
def charscore(text):
 u=text.encode('utf-16le');scores=[]
 for n in range(2,6):
  for i in range(len(u)//2-n+1):scores.append(max(-5,min(5,math.log((int(tables[n-2,h(u[2*i:2*(i+n)])])+1)/(totals[n-2]/B+1)))))
 return sum(scores)/max(1,len(scores))
def wordscore(words):
 ids=[];scores=[]
 for token in words:
  valid=any(48<=ord(c)<=57 or 65<=ord(c)<=90 or 97<=ord(c)<=122 or 0x3041<=ord(c)<=0x3096 or 0x30a1<=ord(c)<=0x30fa or 0x3400<=ord(c)<=0x9fff or 0x20000<=ord(c)<=0x3134f for c in token)
  if not valid:ids=[];continue
  ids.append(tokenhash(token));ids=ids[-3:]
  for n in range(2,len(ids)+1):scores.append(max(-3,min(3,math.log((int(tables[n+3,h(b''.join(ids[-n:]))])+1)/(totals[n+3]/B+1)))))
 return sum(scores)/max(1,len(scores))
rng=random.Random(2410);pairs=[]
for batch in pq.ParquetFile(R/'000_00000.parquet').iter_batches(batch_size=1000,columns=['text','language_score']):
 for row in batch.to_pylist():
  raw=row['text']
  if not 80<=len(raw)<=40000 or (row['language_score'] or 0)<.8:continue
  text=' '.join(unicodedata.normalize('NFKC',raw).split());digest=hashlib.sha256(text.encode()).digest()
  if int.from_bytes(digest[:4],'big')%100:continue
  text=text[:256];words=tagger.parse(text).split();shuffled=words.copy();rng.shuffle(shuffled)
  chars=list(text);rng.shuffle(chars)
  pairs.append([charscore(text),charscore(''.join(chars)),wordscore(words),wordscore(shuffled)])
  if len(pairs)>=200:break
 if len(pairs)>=200:break
res={'heldout_documents':len(pairs),'character_natural_beats_shuffled':sum(a>b for a,b,c,d in pairs),'word_natural_beats_shuffled':sum(c>d for a,b,c,d in pairs),'test_limitations':'Synthetic disorder discrimination on 200 held-out documents; not kana-kanji accuracy or device latency.','training_words':s['words']}
(R/'evaluation.json').write_text(json.dumps(res,indent=2));print(json.dumps(res))
