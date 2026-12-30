import csv,json,statistics,random,collections,math

F=json.load(open('analysis/window_features.json',encoding='utf-8-sig'))['featureRows']
D={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))}
O={str(x['research_id']):x for x in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))}
wins=['0_6h','6_24h','24_48h','48_72h']; vars=['HR','RR','MAP','SpO2']; cols=[f'{v}_{w}_mean' for w in wins for v in vars]
R=[]; raw=[]; years=[]
for r in F:
 d=D.get(str(r['research_id']),{}); year=d.get('icu_admission_year')
 if d.get('age_years') is None or d['age_years']<18 or year is None: continue
 if sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)<10: continue
 if sum(any(r.get(f'{v}_{w}_n',0)>0 for v in vars) for w in wins)<3: continue
 R.append(r); years.append(int(year)); raw.append([float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols])
train=[i for i,y in enumerate(years) if y<=2024]; test=[i for i,y in enumerate(years) if y>=2025]
if not train or not test: raise RuntimeError('Temporal split has an empty partition')
pars=[]
for j in range(len(cols)):
 z=sorted(raw[i][j] for i in train if raw[i][j] is not None)
 lo=z[int(.01*(len(z)-1))]; hi=z[int(.99*(len(z)-1))]; med=statistics.median(z)
 clipped=[min(hi,max(lo,raw[i][j])) for i in train if raw[i][j] is not None]
 mean=statistics.mean(clipped); sd=statistics.pstdev(clipped) or 1
 pars.append((lo,hi,med,mean,sd))
def transform(x): return [((min(hi,max(lo,v))-mean)/sd if v is not None else (med-mean)/sd) for v,(lo,hi,med,mean,sd) in zip(x,pars)]
X=[transform(x) for x in raw]
def dist(a,b): return sum((u-v)**2 for u,v in zip(a,b))
def fit(k,seed):
 rng=random.Random(seed); C=[X[train[rng.randrange(len(train))]][:]]
 while len(C)<k:
  ds=[min(dist(X[i],c) for c in C) for i in train]; total=sum(ds); q=rng.random()*total; acc=0
  for i,v in zip(train,ds):
   acc+=v
   if acc>=q: C.append(X[i][:]); break
 L=[-1]*len(X)
 for _ in range(100):
  new=L[:]
  for i in train: new[i]=min(range(k),key=lambda c:dist(X[i],C[c]))
  if new==L: break
  L=new
  for c in range(k):
   g=[X[i] for i in train if L[i]==c]
   if g: C[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 inertia=sum(dist(X[i],C[L[i]]) for i in train)
 return C,L,inertia
fits=[fit(3,s) for s in range(11,21)]; centers,labels,_=min(fits,key=lambda z:z[2])
for i in test: labels[i]=min(range(3),key=lambda c:dist(X[i],centers[c]))
def sil(indices):
 rng=random.Random(2026); sample=rng.sample(indices,min(250,len(indices))); vals=[]
 for i in sample:
  own=[j for j in sample if j!=i and labels[j]==labels[i]]
  others=[c for c in range(3) if c!=labels[i] and any(labels[j]==c for j in sample)]
  if not own or not others: continue
  a=statistics.mean(math.sqrt(dist(X[i],X[j])) for j in own)
  b=min(statistics.mean(math.sqrt(dist(X[i],X[j])) for j in sample if labels[j]==c) for c in others)
  vals.append((b-a)/max(a,b))
 return len(sample),statistics.mean(vals) if vals else None
with open('analysis/temporal_validation.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f); w.writerow(['partition','years','n','cluster','cluster_n','known_outcomes_n','deaths','mortality_pct','silhouette_sample_n','silhouette_sample_mean'])
 for part,idx in [('train_<=2024',train),('validation_>=2025',test)]:
  sn,ss=sil(idx)
  for c in range(3):
   members=[i for i in idx if labels[i]==c]; known=[O.get(str(R[i]['research_id']),{}) for i in members]; known=[o for o in known if o.get('outcome_known')==1]; deaths=sum(int(o['hospital_death']) for o in known)
   w.writerow([part,'2022-2024' if part.startswith('train') else '2025-2026',len(idx),c+1,len(members),len(known),deaths,round(100*deaths/len(known),1) if known else '',sn,round(ss,4) if ss is not None else ''])
print('temporal split train',len(train),'validation',len(test),'train years',min(years[i] for i in train),max(years[i] for i in train),'validation years',min(years[i] for i in test),max(years[i] for i in test))
