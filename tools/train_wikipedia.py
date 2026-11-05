#!/usr/bin/env python3
"""Offline reproducible Wikipedia subset trainer. Requires numpy and pyarrow.
Source text is not bundled; source URLs, filtering and actual counts are recorded.
"""
import argparse, collections, hashlib, json, re, struct, unicodedata
from pathlib import Path
import numpy as np

def hashes(text, n):
    u=np.frombuffer(text.encode('utf-16le'),dtype='<u2').astype(np.uint32)
    size=len(u)-n+1
    if size<=0:return np.zeros(0,dtype=np.uint32)
    h=np.full(size,0x811c9dc5,dtype=np.uint32)
    for k in range(n):
        v=u[k:k+size]
        h=(h^(v&255))*np.uint32(0x01000193)
        h=(h^(v>>8))*np.uint32(0x01000193)
    return h

def main():
    import pyarrow.parquet as pq
    ap=argparse.ArgumentParser();ap.add_argument('parquet');ap.add_argument('--root',default='source');ap.add_argument('--documents',type=int,default=20000)
    args=ap.parse_args();root=Path(args.root); bits=17;mask=(1<<bits)-1
    tables=[np.zeros(1<<bits,dtype=np.uint64) for _ in range(4)];totals=[0]*4
    seen=set(); words=collections.Counter();sources=[];units=lines=0;heldout=0
    for batch in pq.ParquetFile(args.parquet).iter_batches(batch_size=128):
        for row in batch.to_pylist():
            ident=str(row['id'])
            if int(hashlib.sha256(ident.encode()).hexdigest()[:8],16)%10==0:
                heldout+=1;continue
            accepted=0
            for raw in row['text'].splitlines():
                text=' '.join(unicodedata.normalize('NFKC',raw).split())
                if not 25<=len(text)<=4000 or not re.search('[ぁ-ん]',text):continue
                if 'http://' in text or 'https://' in text:continue
                key=hashlib.sha256(text.encode()).digest()
                if key in seen:continue
                seen.add(key);accepted+=1;lines+=1;units+=len(text.encode('utf-16le'))//2
                for i,n in enumerate(range(2,6)):
                    h=hashes(text,n)&mask
                    np.add.at(tables[i],h,1);totals[i]+=len(h)
                words.update(w for w in re.findall('[ァ-ヴー]+',text) if 4<=len(w)<=24 and not w.startswith('ー') and len(set(w))>=3)
            if accepted:sources.append({'id':ident,'url':row['url'],'title':row['title']})
            if len(sources)>=args.documents:break
        if len(sources)>=args.documents:break
    assets=root/'app/src/main/assets'
    out=assets/'jp_web_corpus_lm_v1.bin'
    with out.open('wb') as f:
        f.write(b'FQLM1\0\0\0');f.write(struct.pack('>iiiiqq',1,bits,2,5,units,lines))
        for total,table in zip(totals,tables):f.write(struct.pack('>q',total));f.write(np.minimum(table,0xffffffff).astype('>u4').tobytes())
    selected=[(w,c) for w,c in words.most_common() if c>=8][:4000]
    with (assets/'jp_web_words.tsv').open('w') as f:
        f.write('# Wikipedia-derived katakana words; see training/wiki-manifest.json\n')
        for word,count in selected:
            reading=''.join(chr(ord(c)-0x60) if 'ァ'<=c<='ヶ' else c for c in word)
            f.write(reading+'\t'+word+'\n')
    report={'dataset':'wikimedia/wikipedia','subset':'20231101.ja','shard':'train-00014-of-00015.parquet','input_sha256':hashlib.sha256(Path(args.parquet).read_bytes()).hexdigest(),'license':'CC-BY-SA-3.0 / GFDL (dataset card)','documents':len(sources),'heldout_documents_skipped':heldout,'training_utf16_units':units,'training_lines':lines,'katakana_words':len(selected),'bucket_bits':bits,'orders':[2,3,4,5],'model_sha256':hashlib.sha256(out.read_bytes()).hexdigest(),'sources':sources}
    (root/'training/wiki-manifest.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps({k:v for k,v in report.items() if k!='sources'},ensure_ascii=False,indent=2))
if __name__=='__main__':main()
