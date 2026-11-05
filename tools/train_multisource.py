#!/usr/bin/env python3
"""Train bounded supplementary statistics and extract web vocabulary; see training/MULTISOURCE-README.md."""
import sys,json,hashlib,unicodedata,re,struct,lzma,csv
from pathlib import Path
import numpy as np
from train_wikipedia import hashes
root,cache=map(Path,sys.argv[1:3]);assets=root/'app/src/main/assets'
bits=16;mask=(1<<bits)-1;tables=[np.zeros(1<<bits,dtype=np.uint64) for _ in range(4)];totals=[0]*4
seen=set();lines=units=records=0
for row in json.loads((cache/'dolly-ja.json').read_text()):
 if str(row.get('input','')).strip():continue
 records+=1
 for raw in (str(row.get('instruction',''))+'\n'+str(row.get('output',''))).splitlines():
  text=' '.join(unicodedata.normalize('NFKC',raw).split())
  if not 8<=len(text)<=2500 or not re.search('[ぁ-ん]',text) or re.search(r'https?://|\S+@\S+',text):continue
  digest=hashlib.sha256(text.encode()).digest()
  if digest in seen:continue
  seen.add(digest);lines+=1;units+=len(text.encode('utf-16le'))//2
  for i,n in enumerate(range(2,6)):
   h=hashes(text,n)&mask;np.add.at(tables[i],h,1);totals[i]+=len(h)
with (assets/'jp_dialogue_corpus.bin').open('wb') as f:
 f.write(b'FQLM1\0\0\0');f.write(struct.pack('>iiiiqq',1,bits,2,5,units,lines))
 for total,table in zip(totals,tables):f.write(struct.pack('>q',total));f.write(np.minimum(table,0xffffffff).astype('>u4').tobytes())
existing=set()
for p in assets.glob('*.tsv'):
 if p.name in {'jp_neologd.tsv','jp_colloquial.tsv'}:continue
 for line in p.read_text().splitlines():
  fields=line.split('\t')
  if len(fields)>1:existing.update((fields[0],s) for s in fields[1:])
words={}
with lzma.open(cache/'neologd.csv.xz','rt') as f:
 for row in csv.reader(f):
  if len(row)<12:continue
  surface=row[0];reading=''.join(chr(ord(c)-96) if 'ァ'<=c<='ヶ' else c for c in row[11])
  if not re.fullmatch('[ぁ-んー]{4,28}',reading) or len(surface)>40 or re.search(r'[\d,\t]',surface):continue
  key=(reading,surface)
  if key in existing:continue
  cost=int(row[3]);words[key]=min(cost,words.get(key,cost))
selected=sorted(words,key=lambda k:(words[k],k))[:40000]
(assets/'jp_neologd.tsv').write_text('# NEologd 20200910 / Apache 2.0; see licenses/NEOLOGD-COPYING.txt\n'+''.join(r+'\t'+s+'\n' for r,s in selected))
report=dict(dolly_records_without_input=records,training_lines=lines,training_utf16_units=units,new_neologd_pairs=len(selected),dolly_sha256=hashlib.sha256((cache/'dolly-ja.json').read_bytes()).hexdigest(),neologd_sha256=hashlib.sha256((cache/'neologd.csv.xz').read_bytes()).hexdigest())
(root/'training/multisource-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2));print(report)
