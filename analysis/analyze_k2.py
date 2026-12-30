import csv,json,math,statistics
C=list(csv.DictReader(open('analysis/t0_trajectory_clusters_exploratory.csv',encoding='utf-8-sig')));O={str(x['research_id']):x for x in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))};D={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))};groups={1:[],2:[]};obs=[]
for c in C:
 sid=c['research_id'];k=int(c['cluster_k2']);o=O.get(sid,{});d=D.get(sid,{})
 if o.get('outcome_known')==1:groups[k].append(o)
 if o.get('outcome_known')==1 and d.get('age_years') is not None and d.get('male') is not None:obs.append((k,int(o['hospital_death']),float(d['age_years']),int(d['male']),int(d.get('cohort_source')=='icd')))
with open('analysis/k2_outcome_association.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['cluster','known_outcomes_n','hospital_deaths','mortality_pct','icu_los_n','icu_los_median_hours'])
 for k,rs in sorted(groups.items()):
  ds=sum(int(x['hospital_death']) for x in rs);los=[float(x['icu_los_hours']) for x in rs if x['icu_los_hours'] not in ('',None)];w.writerow([k,len(rs),ds,round(100*ds/len(rs),1),len(los),round(statistics.median(los),1) if los else ''])
ages=[x[2] for x in obs];am=statistics.mean(ages);asd=statistics.pstdev(ages) or 1;A=[[1,int(k==2),(age-am)/asd,male,icd] for k,y,age,male,icd in obs];Y=[x[1] for x in obs];pdim=5;beta=[0.0]*pdim
def inv(M):
 n=len(M);a=[M[i][:]+[float(i==j) for j in range(n)] for i in range(n)]
 for j in range(n):
  q=max(range(j,n),key=lambda i:abs(a[i][j]));a[j],a[q]=a[q],a[j];v=a[j][j]
  if abs(v)<1e-10:raise ValueError('singular model matrix')
  a[j]=[v0/v for v0 in a[j]]
  for i in range(n):
   if i!=j:
    v=a[i][j];a[i]=[u-v*w for u,w in zip(a[i],a[j])]
 return [r[n:] for r in a]
for _ in range(100):
 P=[1/(1+math.exp(-max(-30,min(30,sum(a*b for a,b in zip(x,beta)))))) for x in A];G=[sum(x[j]*(y-q) for x,y,q in zip(A,Y,P)) for j in range(pdim)];I=[[sum(x[j]*x[k]*q*(1-q) for x,q in zip(A,P)) for k in range(pdim)] for j in range(pdim)];II=inv(I);step=[sum(II[j][k]*G[k] for k in range(pdim)) for j in range(pdim)];beta=[b+d for b,d in zip(beta,step)]
 if max(map(abs,step))<1e-7:break
SE=[math.sqrt(inv(I)[i][i]) for i in range(pdim)];names=['intercept','cluster2_vs1','age_per_SD','male','ICD_cohort_vs_label']
with open('analysis/k2_adjusted_mortality_logistic.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['term','n','deaths','OR','CI95_low','CI95_high','p_wald'])
 for name,b,se in zip(names,beta,SE):w.writerow([name,len(obs),sum(Y),round(math.exp(b),3),round(math.exp(b-1.96*se),3),round(math.exp(b+1.96*se),3),round(math.erfc(abs(b/se)/math.sqrt(2)),6)])
print('k2 analytic n',len(obs),'deaths',sum(Y))
