import json,csv,statistics,random,math,os
from collections import Counter
D=json.load(open('analysis/window_features.json',encoding='utf-8-sig')); rows=D['featureRows']; demo={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))}; rows=[r for r in rows if demo.get(str(r['research_id']),{}).get('age_years') is not None and demo[str(r['research_id'])]['age_years']>=18]; windows=['0_6h','6_24h','24_48h','48_72h']; base=['HR','RR','MAP','SpO2']; cols=[f'{v}_{w}_mean' for w in windows for v in base]
# patient-level window coverage
with open('analysis/t0_window_coverage.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['window','variable','patients_with_data','cohort_n','coverage_pct','record_count'])
 for win in windows:
  for v in ['HR','RR','MAP','SpO2','FiO2','PEEP','Lactate','WBC','Platelet','Creatinine','Bilirubin','PCT','CRP','pH']:
   n=sum(r.get(f'{v}_{win}_n',0)>0 for r in rows); rec=sum(r.get(f'{v}_{win}_n',0) for r in rows); w.writerow([win,v,n,len(rows),round(100*n/len(rows),1),rec])
# Build trajectory vectors, requiring >=10/16 observed vital-sign cells and observations in >=3 of 4 windows.
usable=[]; X=[]
for r in rows:
 obs=sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)
 active=sum(any(r.get(f'{v}_{win}_n',0)>0 for v in base) for win in windows)
 if obs>=10 and active>=3: usable.append(r); X.append([float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r[c] not in ('',None) else None for c in cols])
# Winsorize and median-impute then z-score
for j in range(len(cols)):
 vals=sorted(x[j] for x in X if x[j] is not None)
 if not vals: continue
 lo=vals[int(.01*(len(vals)-1))]; hi=vals[int(.99*(len(vals)-1))]; med=statistics.median(vals)
 for x in X: x[j]=min(hi,max(lo,x[j])) if x[j] is not None else med
 mean=statistics.mean(x[j] for x in X); sd=statistics.pstdev(x[j] for x in X) or 1
 for x in X:x[j]=(x[j]-mean)/sd

def dist(a,b):return sum((u-v)**2 for u,v in zip(a,b))
def fit(k,seed):
 rng=random.Random(seed); centers=[X[rng.randrange(len(X))][:]]
 while len(centers)<k:
  ds=[min(dist(x,c) for c in centers) for x in X]; total=sum(ds)
  if total==0: centers.append(X[len(centers)][:]);continue
  pick=rng.random()*total;acc=0
  for i,d in enumerate(ds):
   acc+=d
   if acc>=pick:centers.append(X[i][:]);break
 labels=[-1]*len(X)
 for _ in range(100):
  new=[min(range(k),key=lambda c:dist(x,centers[c])) for x in X]
  if new==labels:break
  labels=new; groups=[[X[i] for i,z in enumerate(labels) if z==c] for c in range(k)]
  for c,g in enumerate(groups):
   if g:centers[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 inertia=sum(dist(x,centers[z]) for x,z in zip(X,labels));return labels,centers,inertia
results=[]; best={}
for k in range(2,7):
 fits=[fit(k,seed) for seed in range(11,16)]; result=min(fits,key=lambda a:a[2]); labels,centers,inertia=result
 sizes=Counter(labels); results.append((k,inertia,[sizes[i] for i in range(k)]));best[k]=result
# Retain K=2 (best sampled silhouette) and K=3 (historical sensitivity); neither is a validated phenotype.
with open('analysis/t0_trajectory_clusters_exploratory.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['research_id','cluster_k2','cluster_k3']+cols)
 for i,(r,x) in enumerate(zip(usable,X)):w.writerow([r['research_id'],best[2][0][i]+1,best[3][0][i]+1]+[round(v,4) for v in x])
with open('analysis/clustering_metrics.txt','w',encoding='utf-8-sig') as f:
 f.write(f'Cohort: {len(rows)} adults; T0 available: {D["withT0"]}; trajectory clustering n: {len(X)}\nFeatures: {", ".join(cols)}\nEligibility: at least 10 of 16 observed window-variable means, observations in >=3 of 4 windows. Missing values median-imputed; 1/99% winsorization; z-score scaling. K-means++ 5 starts per k, seed range 11-15.\n')
 for z in results:f.write(f'k={z[0]} inertia={z[1]:.2f} sizes={z[2]} min_cluster_pct={100*min(z[2])/len(X):.1f}%\n')
 f.write('Exports K=2 and K=3 sensitivity assignments; neither is clinically validated. This is flattened four-window K-means, not DTW.\n')
print('usable',len(X),'exported k=2,3; metrics',results)


