import json,csv,statistics,random,math,collections

F=json.load(open('analysis/window_features.json',encoding='utf-8-sig'))['featureRows']
D={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))}
O={str(x['research_id']):x for x in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))}
vars=['HR','RR','MAP','SpO2']; cols=[f'{v}_0_24h_mean' for v in vars]; R=[]; X=[]
for r in F:
 d=D.get(str(r['research_id']),{})
 if d.get('age_years') is None or d['age_years']<18: continue
 if sum(r.get(f'{v}_0_24h_n',0)>0 for v in vars)<3: continue
 R.append(r); X.append([float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols])
for j in range(len(cols)):
 z=sorted(x[j] for x in X if x[j] is not None); lo=z[int(.01*(len(z)-1))]; hi=z[int(.99*(len(z)-1))]; med=statistics.median(z)
 for x in X: x[j]=min(hi,max(lo,x[j])) if x[j] is not None else med
 m=statistics.mean(x[j] for x in X); sd=statistics.pstdev(x[j] for x in X) or 1
 for x in X: x[j]=(x[j]-m)/sd
def dist(a,b): return sum((u-v)**2 for u,v in zip(a,b))
def fit(k,seed):
 rng=random.Random(seed); C=[X[rng.randrange(len(X))][:]]
 while len(C)<k:
  ds=[min(dist(x,c) for c in C) for x in X]; total=sum(ds); q=rng.random()*total; acc=0
  for i,v in enumerate(ds):
   acc+=v
   if acc>=q: C.append(X[i][:]); break
 L=[-1]*len(X)
 for _ in range(100):
  new=[min(range(k),key=lambda c:dist(x,C[c])) for x in X]
  if new==L: break
  L=new
  for c in range(k):
   g=[X[i] for i,l in enumerate(L) if l==c]
   if g: C[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 return L,C,sum(dist(x,C[l]) for x,l in zip(X,L))
random.seed(2026); sample=random.sample(range(len(X)),min(250,len(X))); stats=[]; best={}
for k in range(2,7):
 fs=[fit(k,s) for s in range(11,16)]; L,C,I=min(fs,key=lambda z:z[2]); best[k]=(L,C,I); sil=[]
 for i in sample:
  own=[j for j in sample if j!=i and L[j]==L[i]]
  if not own: continue
  a=statistics.mean(math.sqrt(dist(X[i],X[j])) for j in own)
  b=min(statistics.mean(math.sqrt(dist(X[i],X[j])) for j in sample if L[j]==c) for c in set(L) if c!=L[i])
  sil.append((b-a)/max(a,b))
 cnt=collections.Counter(L); stats.append((k,I,[cnt[i] for i in range(k)],statistics.mean(sil)))
L2=best[2][0]; L3=best[3][0]
with open('analysis/baseline_0_24h_clusters.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f); w.writerow(['research_id','cluster_k2','cluster_k3']+cols)
 for r,x,l2,l3 in zip(R,X,L2,L3): w.writerow([r['research_id'],l2+1,l3+1]+[round(v,4) for v in x])
with open('analysis/baseline_0_24h_k_selection.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f); w.writerow(['k','inertia','cluster_sizes_label_order','min_cluster_pct','silhouette_sample_n','silhouette_sample_mean'])
 for k,I,sizes,sil in stats: w.writerow([k,round(I,2),';'.join(map(str,sizes)),round(100*min(sizes)/len(X),1),len(sample),round(sil,4)])
for k,L in [(2,L2),(3,L3)]:
 groups=collections.defaultdict(list)
 for r,label in zip(R,L):
  o=O.get(str(r['research_id']),{})
  if o.get('outcome_known')==1: groups[label+1].append(o)
 with open(f'analysis/baseline_0_24h_k{k}_outcomes.csv','w',newline='',encoding='utf-8-sig') as f:
  w=csv.writer(f); w.writerow(['cluster','known_outcomes_n','hospital_deaths','mortality_pct'])
  for label,a in sorted(groups.items()):
   deaths=sum(int(x['hospital_death']) for x in a); w.writerow([label,len(a),deaths,round(100*deaths/len(a),1) if a else ''])
print('baseline adult n',len(R),'k metrics',stats)
