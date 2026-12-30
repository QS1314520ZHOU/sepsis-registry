import json,csv,statistics,random,math,collections
D=json.load(open('analysis/window_features.json',encoding='utf-8-sig'));rows=D['featureRows'];demo_pre={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))};rows=[r for r in rows if demo_pre.get(str(r['research_id']),{}).get('age_years') is not None and demo_pre[str(r['research_id'])]['age_years']>=18];wins=['0_6h','6_24h','24_48h','48_72h'];vs=['HR','RR','MAP','SpO2'];cols=[f'{v}_{w}_mean' for w in wins for v in vs]
usable=[];raw=[]
for r in rows:
 if sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)>=10 and sum(any(r.get(f'{v}_{w}_n',0)>0 for v in vs) for w in wins)>=3:
  usable.append(r);raw.append([float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols])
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
   g=[X[i] for i,z in enumerate(lab) if z==c]
   if g:cent[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 return lab
def ari(a,b):
 C=lambda x:x*(x-1)/2;n=len(a);ca=collections.Counter(a);cb=collections.Counter(b);cc=collections.Counter(zip(a,b));s=sum(C(x) for x in cc.values());u=sum(C(x) for x in ca.values());v=sum(C(x) for x in cb.values());t=C(n);e=u*v/t;return (s-e)/((u+v)/2-e) if (u+v)/2!=e else 1
labs=[fit(3,s) for s in range(101,111)];base=labs[0];st=[ari(base,x) for x in labs[1:]]
# Silhouette on EXPORTED cluster labels (not a fresh fit), reproducible 250-sample
try:
 export_rows=list(csv.DictReader(open('analysis/t0_trajectory_clusters_exploratory.csv',encoding='utf-8-sig')))
 export_labels=[int(r['cluster_k3'])-1 for r in export_rows]
except Exception:
 export_labels=base
rng=random.Random(2026);sample=rng.sample(range(len(X)),min(250,len(X)));sil=[]
for i in sample:
 own=[j for j in sample if j!=i and export_labels[j]==export_labels[i]]
 if not own:continue
 a=statistics.mean(math.sqrt(dist(X[i],X[j])) for j in own); b=min(statistics.mean(math.sqrt(dist(X[i],X[j])) for j in sample if export_labels[j]==c) for c in set(export_labels) if c!=export_labels[i]);sil.append((b-a)/max(a,b))
with open('analysis/cluster_stability.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['method','repetitions','ARI_vs_seed101_mean','ARI_min','silhouette_sample_n','silhouette_sample_mean']);w.writerow(['K-means++ k=3; seeds 101-110 (ARI); silhouette on exported labels',10,round(statistics.mean(st),4),round(min(st),4),len(sil),round(statistics.mean(sil),4)])
# Logistic model: death ~ cluster + age + sex (complete cases only)
cl={r['research_id']:int(r['cluster_k3']) for r in csv.DictReader(open('analysis/t0_trajectory_clusters_exploratory.csv',encoding='utf-8-sig'))};out={str(r['research_id']):r for r in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))};demo={str(r['research_id']):r for r in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))}
obs=[]
for sid,k in cl.items():
 d=demo.get(sid,{});o=out.get(sid,{})
 if d.get('age_years') is not None and d.get('male') is not None and o.get('hospital_death') is not None:obs.append((k,int(o['hospital_death']),float(d['age_years']),int(d['male']),int(d.get('cohort_source')=='icd')))
ages=[x[2] for x in obs];am=statistics.mean(ages);asd=statistics.pstdev(ages) or 1
A=[[1,int(k==2),int(k==3),(age-am)/asd,male,source_icd] for k,y,age,male,source_icd in obs];Y=[y for k,y,age,male,source_icd in obs]
def inv(M):
 n=len(M);a=[M[i][:]+[float(i==j) for j in range(n)] for i in range(n)]
 for j in range(n):
  q=max(range(j,n),key=lambda i:abs(a[i][j]));a[j],a[q]=a[q],a[j];v=a[j][j]
  if abs(v)<1e-10:raise ValueError('singular information matrix')
  a[j]=[z/v for z in a[j]]
  for i in range(n):
   if i!=j:
    v=a[i][j];a[i]=[u-v*w for u,w in zip(a[i],a[j])]
 return [r[n:] for r in a]
beta=[0.0]*6
for _ in range(100):
 p=[1/(1+math.exp(-max(-30,min(30,sum(a*b for a,b in zip(x,beta)))))) for x in A];g=[sum(x[j]*(y-q) for x,y,q in zip(A,Y,p)) for j in range(6)];info=[[sum(x[j]*x[k]*q*(1-q) for x,q in zip(A,p)) for k in range(6)] for j in range(6)];ii=inv(info);step=[sum(ii[j][k]*g[k] for k in range(6)) for j in range(6)];beta=[b+d for b,d in zip(beta,step)]
 if max(map(abs,step))<1e-7:break
# recompute info at final beta for SE
p=[1/(1+math.exp(-max(-30,min(30,sum(a*b for a,b in zip(x,beta)))))) for x in A]
info=[[sum(x[j]*x[k]*q*(1-q) for x,q in zip(A,p)) for k in range(6)] for j in range(6)]
se=[math.sqrt(inv(info)[i][i]) for i in range(6)];names=['intercept','cluster2_vs1','cluster3_vs1','age_per_SD','male','ICD_cohort_vs_label'];
with open('analysis/adjusted_mortality_logistic.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['term','complete_case_n', 'deaths','OR','CI95_low','CI95_high','p_wald']);
 for name,b,s in zip(names,beta,se):
  z=b/s;p=math.erfc(abs(z)/math.sqrt(2));w.writerow([name,len(obs),sum(Y),round(math.exp(b),3),round(math.exp(b-1.96*s),3),round(math.exp(b+1.96*s),3),round(p,6)])
print('stable ARI',statistics.mean(st),min(st),'silhouette',statistics.mean(sil),'adjusted N',len(obs),'deaths',sum(Y))




