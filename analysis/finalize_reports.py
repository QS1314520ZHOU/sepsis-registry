import csv,json,statistics,collections
D=json.load(open('analysis/window_features.json',encoding='utf-8-sig'));rows=D['featureRows'];dem={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))};out={str(x['research_id']):x for x in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))};groups=collections.defaultdict(list)
for r in rows:
 sid=str(r['research_id']);d=dem.get(sid,{});o=out.get(sid,{})
 groups['全队列'].append(r)
 if d.get('age_years') is not None and d['age_years']>=18:groups['成人'].append(r)
 if d.get('cohort_source')=='icd':groups['ICD来源'].append(r)
 if d.get('cohort_source')=='diagnosis_label':groups['诊断标签来源'].append(r)
 if o.get('outcome_known')==1:groups['结局已知'].append(r)
 if o.get('outcome_known')==1 and o.get('hospital_death')==1:groups['已知结局_死亡'].append(r)
 if o.get('outcome_known')==1 and o.get('hospital_death')==0:groups['已知结局_非死亡'].append(r)
vars=['HR','RR','MAP','SpO2','FiO2','PEEP','Lactate','WBC','Platelet','Creatinine','Bilirubin','PCT','CRP','pH'];wins=['0_6h','6_24h','24_48h','48_72h']
with open('analysis/t0_window_coverage_stratified.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['stratum','window','variable','patients_with_data','stratum_n','coverage_pct','records'])
 for g,rs in groups.items():
  for win in wins:
   for v in vars:
    n=sum(x.get(f'{v}_{win}_n',0)>0 for x in rs);nrec=sum(x.get(f'{v}_{win}_n',0) for x in rs);w.writerow([g,win,v,n,len(rs),round(100*n/len(rs),1) if rs else '',nrec])
cl=list(csv.DictReader(open('analysis/t0_trajectory_clusters_exploratory.csv',encoding='utf-8-sig')));om=out;g=collections.defaultdict(list)
for x in cl:
 o=om.get(x['research_id'])
 if o and o['outcome_known']==1:g[int(x['cluster_k3'])].append(o)
with open('analysis/cluster_outcome_association.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['cluster','known_outcomes_n','hospital_deaths','mortality_pct','icu_los_n','icu_los_median_hours'])
 for k,arr in sorted(g.items()):
  ds=sum(int(x['hospital_death']) for x in arr);los=[float(x['icu_los_hours']) for x in arr if x['icu_los_hours'] not in ('',None)];w.writerow([k,len(arr),ds,round(100*ds/len(arr),1),len(los),round(statistics.median(los),1) if los else ''])
cols=[x for x in cl[0] if x not in ('research_id','cluster_k2','cluster_k3')];grp=collections.defaultdict(list)
for x in cl:grp[int(x['cluster_k3'])].append(x)
with open('analysis/cluster_profiles_zscore.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f);w.writerow(['cluster','n']+cols)
 for k,rs in sorted(grp.items()):w.writerow([k,len(rs)]+[round(statistics.mean(float(x[c]) for x in rs),3) for c in cols])
