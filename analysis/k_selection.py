import json,csv,statistics,random,math,collections
D=json.load(open('analysis/window_features.json',encoding='utf-8-sig'));demo={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))};wins=['0_6h','6_24h','24_48h','48_72h'];vs=['HR','RR','MAP','SpO2'];cols=[f'{v}_{w}_mean' for w in wins for v in vs];R=[];raw=[]
for r in D['featureRows']:
 d=demo.get(str(r['research_id']),{})
 if d.get('age_years') is None or d['age_years']<18:continue
 if sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)<10 or sum(any(r.get(f'{v}_{w}_n',0)>0 for v in vs) for w in wins)<3:continue
 R.append(r);raw.append([float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols])
X=[x[:] for x in raw]
for j in range(len(cols)):
 z=sorted(x[j] for x in X if x[j] is not None);lo=z[int(.01*(len(z)-1))];hi=z[int(.99*(len(z)-1))];med=statistics.median(z)
 for x in X:x[j]=min(hi,max(lo,x[j])) if x[j] is not None else med
 m=statistics.mean(x[j] for x in X);sd=statistics.pstdev(x[j] for x in X) or 1
 for x in X:x[j]=(x[j]-m)/sd
def dist(a,b):return sum((u-v)**2 for u,v in zip(a,b))
def fit(k,seed):
 rng=random.Random(seed);cent=[X[rng.randrange(len(X))][:]]
 while len(cent)<k:
  ds=[min(dist(x,c) for c in cent) for x in X];tot=sum(ds);q=rng.random()*tot;acc=0
  for i,v in enumerate(ds):
   acc+=v
   if acc>=q:cent.append(X[i][:]);break
 lab=[-1]*len(X)
 for _ in range(100):
  new=[min(range(k),key=lambda c:dist(x,cent[c])) for x in X]
  if new==lab:break
  lab=new
  for c in range(k):
   g=[X[i] for i,l in enumerate(lab) if l==c]
   if g:cent[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 return lab,cent,sum(dist(x,cent[l]) for x,l in zip(X,lab))
rng=random.Random(42);sample=rng.sample(range(len(X)),min(250,len(X)));out=[]
for k in range(2,7):
 fits=[fit(k,s) for s in range(11,16)];lab,cent,inertia=min(fits,key=lambda z:z[2]);sil=[]
 for i in sample:
  own=[j for j in sample if j!=i and lab[j]==lab[i]]
  if not own:continue
  a=statistics.mean(math.sqrt(dist(X[i],X[j])) for j in own);bs=[statistics.mean(math.sqrt(dist(X[i],X[j])) for j in sample if lab[j]==c) for c in set(lab) if c!=lab[i]]
  if bs:sil.append((min(bs)-a)/max(a,min(bs)))
 out.append((k,inertia,collections.Counter(lab),statistics.mean(sil)))
with open('analysis/k_selection_metrics.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['k','inertia','cluster_sizes_label_order','min_cluster_pct','silhouette_sample_n','silhouette_sample_mean'])
 for k,it,c,s in out:w.writerow([k,round(it,2),';'.join(map(str,[c[i] for i in range(k)])),round(100*min(c.values())/len(X),1),len(sample),round(s,4)])
print('n',len(X),out)
