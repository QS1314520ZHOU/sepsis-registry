import json,csv,statistics,random,math,collections
D=json.load(open('analysis/window_features.json',encoding='utf-8-sig'));R=D['featureRows'];demo={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))};wins=['0_6h','6_24h','24_48h','48_72h'];vs=['HR','RR','MAP','SpO2'];cols=[f'{v}_{w}_mean' for w in wins for v in vs]
R=[r for r in R if demo.get(str(r['research_id']),{}).get('age_years') is not None and demo[str(r['research_id'])]['age_years']>=18 and sum(r.get(c.replace('_mean','_n'),0)>0 for c in cols)>=10 and sum(any(r.get(f'{v}_{w}_n',0)>0 for v in vs) for w in wins)>=3]
raw=[[float(r[c]) if r.get(c.replace('_mean','_n'),0)>0 and r.get(c) not in ('',None) else None for c in cols] for r in R]
labels={x['research_id']:int(x['cluster_k3'])-1 for x in csv.DictReader(open('analysis/t0_trajectory_clusters_exploratory.csv',encoding='utf-8-sig'))};ref=[labels[str(r['research_id'])] for r in R]
def prep(train, allx):
 pars=[]
 for j in range(len(cols)):
  z=sorted(x[j] for x in train if x[j] is not None);lo=z[int(.01*(len(z)-1))];hi=z[int(.99*(len(z)-1))];med=statistics.median(z);clip=[min(hi,max(lo,x[j])) for x in train if x[j] is not None];m=statistics.mean(clip);sd=statistics.pstdev(clip) or 1;pars.append((lo,hi,med,m,sd))
 def tx(dat):return [[((min(hi,max(lo,x[j]))-m)/sd if x[j] is not None else (med-m)/sd) for j,(lo,hi,med,m,sd) in enumerate(pars)] for x in dat]
 return tx(train),tx(allx)
def dist(a,b):return sum((u-v)**2 for u,v in zip(a,b))
def train_predict(seed,ratio=.8):
 rg=random.Random(seed);idx=list(range(len(raw)));rg.shuffle(idx);tr=idx[:int(len(idx)*ratio)];Xt,Xall=prep([raw[i] for i in tr],raw);k=3;cent=[Xt[rg.randrange(len(Xt))][:]]
 while len(cent)<k:
  ds=[min(dist(x,c) for c in cent) for x in Xt];total=sum(ds);p=rg.random()*total;a=0
  for i,v in enumerate(ds):
   a+=v
   if a>=p:cent.append(Xt[i][:]);break
 lab=[-1]*len(Xt)
 for _ in range(100):
  new=[min(range(k),key=lambda c:dist(x,cent[c])) for x in Xt]
  if new==lab:break
  lab=new
  for c in range(k):
   g=[Xt[i] for i,z in enumerate(lab) if z==c]
   if g:cent[c]=[sum(x[j] for x in g)/len(g) for j in range(len(cols))]
 return [min(range(k),key=lambda c:dist(x,cent[c])) for x in Xall]
def ari(a,b):
 C=lambda x:x*(x-1)/2;n=len(a);ca=collections.Counter(a);cb=collections.Counter(b);cc=collections.Counter(zip(a,b));s=sum(C(x) for x in cc.values());u=sum(C(x) for x in ca.values());v=sum(C(x) for x in cb.values());t=C(n);e=u*v/t;return (s-e)/((u+v)/2-e) if (u+v)/2!=e else 1
vals=[ari(ref,train_predict(800+i)) for i in range(20)]
with open('analysis/cluster_resampling_stability.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['method','repetitions','subsample_fraction','ARI_vs_full_fit_mean','ARI_min','ARI_max']);w.writerow(['K-means++ k=3; stratification not applied',20,.8,round(statistics.mean(vals),4),round(min(vals),4),round(max(vals),4)])
print('n',len(R),'bootstrap/subsample ARI mean,min,max',statistics.mean(vals),min(vals),max(vals))



