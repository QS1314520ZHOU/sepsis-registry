import csv,json,random,collections

demo={str(x['research_id']):x for x in json.load(open('analysis/deidentified_demographics.json',encoding='utf-8-sig'))}
out={str(x['research_id']):x for x in json.load(open('analysis/deidentified_outcomes.json',encoding='utf-8-sig'))}
rng=random.Random(20261126); strata=collections.defaultdict(list)
for sid,d in demo.items():
 o=out.get(sid,{})
 if d.get('age_years') is None or d['age_years']<18 or o.get('outcome_known')!=1: continue
 strata[(d.get('cohort_source'),int(o['hospital_death']))].append(sid)
chosen=[]
for key in [('icd',1),('icd',0),('diagnosis_label',1),('diagnosis_label',0)]:
 pool=strata[key]
 if len(pool)<25: raise RuntimeError(f'Insufficient eligible cases in stratum {key}: {len(pool)}')
 chosen.extend((sid,key) for sid in rng.sample(pool,25))
rng.shuffle(chosen)
mapping=[]
with open('analysis/clinical_review_blinded_template.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f); w.writerow(['review_id','sepsis3_status','suspected_infection','acute_organ_dysfunction','onset_time_confirmed','episode_match_confirmed','reviewer_id','review_notes'])
 for i,(sid,key) in enumerate(chosen,1):
  rid=f'R{i:03d}'; w.writerow([rid,'','','','','','','']); mapping.append((rid,sid,key))
with open('analysis/clinical_review_key_restricted.csv','w',newline='',encoding='utf-8-sig') as f:
 w=csv.writer(f); w.writerow(['review_id','research_id']); w.writerows((rid,sid) for rid,sid,_ in mapping)
counts=collections.Counter((src,'death' if death else 'non_death') for _,(src,death) in chosen)
with open('analysis/clinical_review_sample_design.json','w',encoding='utf-8') as f:
 json.dump({'n':len(chosen),'adult_only':True,'sampling':'25 per cohort_source x known hospital outcome stratum; outcome and source labels excluded from blinded template','seed':20261126,'strata_counts':{f'{k[0]}_{k[1]}':v for k,v in counts.items()},'keep_mapping_file_separate':True},f,ensure_ascii=False,indent=2)
print('prepared blinded clinical review sample',len(chosen),'strata',dict(counts))

