import os,json,time,hashlib,sqlite3,re,unicodedata,ctypes,struct,concurrent.futures,zipfile
from pathlib import Path
import numpy as np
import pyarrow.parquet as pq
R=Path(__file__).resolve().parent;BITS=20;B=1<<BITS;TARGET=2_000_000_000
REV='af9c13333eb981300149d5ca60a8e9d659b276b9'
def init():
 global tagger,lib,t,z
 import fugashi,unidic_lite
 tagger=fugashi.Tagger('-d '+unidic_lite.DICDIR+' -Owakati');lib=ctypes.CDLL(str(R/'ngram.so'))
 lib.train.argtypes=[ctypes.c_void_p,ctypes.c_void_p,ctypes.c_uint,ctypes.c_void_p,ctypes.c_size_t,ctypes.c_void_p,ctypes.c_size_t];lib.train.restype=ctypes.c_uint64
 t=np.zeros((7,B),dtype=np.uint32);z=np.zeros(7,dtype=np.uint64)
def work(task):
 i,texts=task;t.fill(0);z.fill(0);words=units=0
 for text in texts:
  u=text.encode('utf-16le');w=tagger.parse(text).encode();words+=lib.train(t.ctypes.data,z.ctypes.data,BITS,u,len(u)//2,w,len(w));units+=len(u)//2
 p=R/'chunks'/f'{i:09d}.bin';t.tofile(p);return str(p),z.tolist(),words,units,len(texts)
def main():
 (R/'chunks').mkdir(exist_ok=True);manifest=R/'progress.json';shards=json.loads((R/'shards.json').read_text())
 if manifest.exists():
  s=json.loads(manifest.read_text());counts=np.load(R/s['checkpoint']);totals=np.array(s['totals'],dtype=np.uint64)
 else:
  s=dict(dataset='HuggingFaceFW/fineweb-2',revision=REV,target_words=TARGET,words=0,utf16_units=0,documents=0,rows_seen=0,duplicates=0,heldout=0,filtered=0,checkpoint=None,completed=False,sources=[],elapsed_seconds=0)
  counts=np.zeros((7,B),dtype=np.uint64);totals=np.zeros(7,dtype=np.uint64)
 db=sqlite3.connect(R/'seen.sqlite');db.execute('PRAGMA journal_mode=WAL');db.execute('PRAGMA synchronous=NORMAL');db.execute('CREATE TABLE IF NOT EXISTS seen(digest BLOB PRIMARY KEY,row_id INTEGER NOT NULL) WITHOUT ROWID');db.execute('DELETE FROM seen WHERE row_id > ?',(s['rows_seen'],));db.commit()
 start=time.monotonic();elapsed=s['elapsed_seconds'];initial=s['words'];rownum=0;job=s['rows_seen']//1000;last_save=s['words']//250000000
 def checkpoint():
  nonlocal last_save
  old=s['checkpoint'];name=f"checkpoint-{s['rows_seen']:010d}.npy";np.save(R/name,counts);db.commit();s['checkpoint']=name;s['totals']=[int(v) for v in totals];s['elapsed_seconds']=elapsed+time.monotonic()-start;s['completed']=s['words']>=TARGET;s['words_per_second_this_run']=(s['words']-initial)/max(time.monotonic()-start,.01)
  p=manifest.with_suffix('.tmp');p.write_text(json.dumps(s,ensure_ascii=False,indent=2));os.replace(p,manifest)
  if old and old!=name:(R/old).unlink(missing_ok=True)
  print(json.dumps({k:s[k] for k in ['words','documents','rows_seen','duplicates','heldout','elapsed_seconds','completed']}),flush=True)
  milestone=s['words']//250000000
  if milestone>last_save or s['completed']:
   backup=sqlite3.connect(R/'backup.sqlite');db.backup(backup);backup.close()
   tmp=R/'FlickQ-training-checkpoint.partial.zip'
   with zipfile.ZipFile(tmp,'w',zipfile.ZIP_DEFLATED,compresslevel=1) as zf:
    for p in [R/name,manifest,R/'backup.sqlite',R/'train.py',R/'ngram.cpp',R/'shards.json']:
     zf.write(p,'seen.sqlite' if p.name=='backup.sqlite' else p.name)
   (R/'backup.sqlite').unlink();os.replace(tmp,R/'FlickQ-training-checkpoint.zip');last_save=milestone
 def merge(pending):
  for f in pending:
   path,z,w,u,d=f.result();counts[:]+=np.fromfile(path,dtype=np.uint32).reshape(7,B);Path(path).unlink();totals[:]+=np.array(z,dtype=np.uint64);s['words']+=w;s['utf16_units']+=u;s['documents']+=d
 with concurrent.futures.ProcessPoolExecutor(max_workers=7,initializer=init) as pool:
  for shard in ([] if s['completed'] else shards):
   file=R/Path(shard['path']).name
   if not file.exists():print('NEED_SHARD '+shard['path'],flush=True);break
   if not any(x['path']==shard['path'] for x in s['sources']):
    h=hashlib.sha256()
    with file.open('rb') as f:
     for block in iter(lambda:f.read(8<<20),b''):h.update(block)
    if h.hexdigest()!=shard['lfs']['oid']:raise RuntimeError('Shard SHA mismatch')
    s['sources'].append(dict(path=shard['path'],sha256=h.hexdigest(),bytes=file.stat().st_size))
   pending=[]
   for batch in pq.ParquetFile(file).iter_batches(batch_size=1000,columns=['text','language_score']):
    if rownum+batch.num_rows<=s['rows_seen']:rownum+=batch.num_rows;continue
    texts=[]
    for row in batch.to_pylist():
     rownum+=1
     if rownum<=s['rows_seen']:continue
     raw=row['text']
     if not 80<=len(raw)<=40000 or (row.get('language_score') or 0)<.8 or not re.search('[ぁ-んァ-ン]',raw):s['filtered']+=1;continue
     text=' '.join(unicodedata.normalize('NFKC',raw).split());h=hashlib.sha256(text.encode()).digest()
     try:db.execute('INSERT INTO seen VALUES (?,?)',(h,rownum))
     except sqlite3.IntegrityError:s['duplicates']+=1;continue
     if int.from_bytes(h[:4],'big')%100==0:s['heldout']+=1;continue
     texts.append(text)
    job+=1;pending.append(pool.submit(work,(job,texts)))
    if len(pending)>=49:
     merge(pending);pending.clear();s['rows_seen']=rownum;checkpoint()
     if s['completed']:break
   if pending:merge(pending);s['rows_seen']=rownum;checkpoint()
   if s['completed']:break
 for name,begin,end,orders,magic,amount in [('jp_billion_char_lm.bin',0,4,(2,5),b'FQLM1\0\0\0',s['utf16_units']),('jp_billion_word_lm.bin',4,7,(1,3),b'FQWL1\0\0\0',s['words'])]:
  with (R/name).open('wb') as f:
   f.write(magic);f.write(struct.pack('>iiiiqq',1,BITS,*orders,amount,s['documents']))
   for i in range(begin,end):f.write(struct.pack('>q',int(totals[i])));f.write(np.minimum(counts[i],0xffffffff).astype('>u4').tobytes())
 s['artifacts']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in R.glob('jp_billion_*_lm.bin')};manifest.write_text(json.dumps(s,ensure_ascii=False,indent=2));db.close();print('FINISHED '+str(s['completed']),flush=True)
if __name__=='__main__':main()
