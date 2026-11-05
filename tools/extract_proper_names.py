#!/usr/bin/env python3
"""Bounded NEologd proper-name supplement, Apache 2.0; no neural retraining."""
import csv,lzma,re,json,hashlib,sys
from pathlib import Path
root=Path(sys.argv[1]);data=Path(sys.argv[2]);assets=root/'app/src/main/assets'
existing=set()
for p in assets.glob('*.tsv'):
 if p.name=='jp_proper_names.tsv':continue
 for line in p.read_text().splitlines():
  f=line.split('\t')
  if len(f)>1:existing.update((f[0],s) for s in f[1:])
groups={k:{} for k in ['人名','地域','組織']}
with lzma.open(data,'rt') as f:
 for r in csv.reader(f):
  if len(r)<12 or r[5]!='固有名詞' or r[6] not in groups:continue
  reading=''.join(chr(ord(c)-96) if 'ァ'<=c<='ヶ' else c for c in r[11]);surface=r[0]
  if not re.fullmatch('[ぁ-んー]{4,32}',reading) or not 2<=len(surface)<=32 or re.search(r'[\d,\t\s]',surface):continue
  key=(reading,surface)
  if key in existing:continue
  g=groups[r[6]];g[key]=min(int(r[3]),g.get(key,int(r[3])))
selected=[];counts={}
for name,g in groups.items():
 values=[k for k in sorted(g,key=lambda k:(g[k],k)) if k not in existing][:20000]
 counts[name]=len(values);selected.extend(values);existing.update(values)
(assets/'jp_proper_names.tsv').write_text('# NEologd 20200910 proper-name supplement / Apache 2.0\n'+''.join(r+'\t'+s+'\n' for r,s in selected))
report={'source':'https://github.com/neologd/mecab-ipadic-neologd/blob/master/seed/mecab-user-dict-seed.20200910.csv.xz','source_sha256':hashlib.sha256(data.read_bytes()).hexdigest(),'counts':counts,'total':len(selected),'examples':selected[:10]}
(root/'training/proper-names-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2));print(json.dumps(report,ensure_ascii=False,indent=2))
