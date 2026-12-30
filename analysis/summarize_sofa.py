import csv, json

data=json.load(open('analysis/sofa_trajectory_features.json',encoding='utf-8-sig'))
rows=data['rows']
windows=['0_6h','6_24h','24_48h','48_72h']
components=['total','resp','plt','bili','cv','renal','gcs']
cohort_n=data.get('cohort_n',2843)
with open('analysis/sofa_t0_window_coverage.csv','w',newline='',encoding='utf-8-sig') as f:
    w=csv.writer(f); w.writerow(['window','component','patients_with_data','cohort_n','coverage_pct','score_records'])
    for win in windows:
        for comp in components:
            n=sum(r.get(f'{comp}_{win}_n',0)>0 for r in rows)
            records=sum(r.get(f'{comp}_{win}_n',0) for r in rows)
            w.writerow([win,comp,n,cohort_n,round(100*n/cohort_n,1),records])
with open('analysis/sofa_trajectory_eligibility.csv','w',newline='',encoding='utf-8-sig') as f:
    w=csv.writer(f); w.writerow(['criterion','patients_n','cohort_n','coverage_pct'])
    for nwin in range(1,5):
        n=sum(sum(r.get(f'total_{win}_n',0)>0 for win in windows)>=nwin for r in rows)
        w.writerow([f'total SOFA in >= {nwin} windows',n,cohort_n,round(100*n/cohort_n,1)])
print('SOFA cohort',cohort_n,'valid records',data.get('validScoreRecords'))
