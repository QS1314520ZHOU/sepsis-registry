import json,csv,statistics,random,math,collections
D=json.load(open('analysis/sofa_trajectory_features.json',encoding='utf-8-sig'));rows=D['rows'];wins=['0_6h','6_24h','24_48h','48_72h'];comps=['total','resp','plt','bili','cv','renal','gcs'];cols=[f'{c}_{w}_mean' for w in wins for c in comps]
# require at least 50% of 28 features observed (>=14), not 2
usable=[r for r in rows if sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)>=14 and sum(r.get('total_'+w+'_n',0)>0 for w in wins)>=3]
X=[[float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols] for r in usable]
active=[j for j in range(len(cols)) if any(x[j] is not None for x in X)];cols=[cols[j] for j in active];X=[[x[j] for j in active] for x in X]
for j in range(len(cols)):
 vals=sorted(x[j] for x in X if x[j] is not None)
 if not vals:continue
 med=statistics.median(vals);lo=vals[int(.01*(len(vals)-1))];hi=vals[int(.99*(len(vals)-1))]
 for x in X:x[j]=min(hi,max(lo,x[j])) if x[j] is not None else med
 mean=statistics.mean(x[j] for x in X);sd=statistics.pstdev(x[j] for x in X) or 1
 for x in X:x[j]=(x[j]-mean)/sd
def dist(a,b):return sum((u-v)**2 for u,v in zip(a,b))
def fit(k,seed):
 rng=random.Random(seed);cent=[X[rng.randrange(len(X))][:]]
 while len(cent)<k:
  ds=[min(dist(x,c) for c in cent) for x in X];total=sum(ds);q=rng.random()*total;acc=0
  for i,v in enumerate(ds):
   acc+=v
   if acc>=q:cent.append(X[i][:]);break
 labels=[-1]*len(X)
 for _ in range(100):
  new=[min(range(k),key=lambda c:dist(x,cent[c])) for x in X]
  if new==labels:break
  labels=new
  for c in range(k):
   g=[X[i] for i,l in enumerate(labels) if l==c]
   if g:cent[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 inertia=sum(dist(x,cent[l]) for x,l in zip(X,labels));return labels,inertia
def ari(a,b):
 n=len(a);comb=lambda x:x*(x-1)//2;ca=collections.Counter(a);cb=collections.Counter(b);cab=collections.Counter(zip(a,b));sumij=sum(comb(v) for v in cab.values());sa=sum(comb(v) for v in ca.values());sb=sum(comb(v) for v in cb.values());tot=comb(n);exp=sa*sb/tot if tot else 0;mx=(sa+sb)/2;return (sumij-exp)/(mx-exp) if mx!=exp else 1
results={};assign={};
for k in [2,3,4]:
 fs=[fit(k,s) for s in range(21,31)]; best=min(fs,key=lambda z:z[1]);results[k]=(best[1],collections.Counter(best[0]));assign[k]=best[0];st=[ari(fs[0][0],z[0]) for z in fs[1:]];print('k',k,'inertia',round(best[1],1),'sizes',sorted(results[k][1].values()),'seed_ARI_mean',round(statistics.mean(st),3))
k=3;labels=assign[k];outcomes=json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'));om={str(o['research_id']):o for o in outcomes};
with open('analysis/sofa_trajectory_clusters_exploratory.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['research_id','sofa_cluster_k3']+cols)
 for r,l,x in zip(usable,labels,X):w.writerow([r['research_id'],l+1]+[round(v,4) for v in x])
with open('analysis/sofa_cluster_outcomes.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['cluster','n','known_outcomes_n','deaths','mortality_pct'])
 for c in range(k):
  known=[om[str(r['research_id'])] for r,l in zip(usable,labels) if l==c and str(r['research_id']) in om and om[str(r['research_id'])].get('outcome_known')==1 and om[str(r['research_id'])].get('hospital_death') is not None]
  deaths=sum(int(o['hospital_death']) for o in known)
  w.writerow([c+1,sum(1 for r,l in zip(usable,labels) if l==c),len(known),deaths,round(100*deaths/len(known),1) if known else ''])
