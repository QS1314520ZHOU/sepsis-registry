import hashlib,json,platform
from datetime import datetime
from pathlib import Path

root=Path('analysis')
script_names=['build_windows.js','build_sofa.js','outcome_link.js','demographic_link.js','mongosh_runner.js','run_cluster.py','validate_and_adjust.py','finalize_reports.py','k_selection.py','resampling_stability.py','analyze_k2.py','summarize_sofa.py','baseline_0_24_cluster.py','temporal_validation.py','prepare_clinical_review_sample.py','run_all.ps1']
output_names=['window_features.json','sofa_trajectory_features.json','deidentified_outcomes.json','deidentified_demographics.json','t0_window_coverage.csv','t0_window_coverage_stratified.csv','t0_trajectory_clusters_exploratory.csv','cluster_outcome_association.csv','k2_outcome_association.csv','adjusted_mortality_logistic.csv','k2_adjusted_mortality_logistic.csv','cluster_stability.csv','cluster_resampling_stability.csv','k_selection_metrics.csv','baseline_0_24h_clusters.csv','baseline_0_24h_k_selection.csv','baseline_0_24h_k2_outcomes.csv','baseline_0_24h_k3_outcomes.csv','sofa_t0_window_coverage.csv','sofa_trajectory_eligibility.csv','temporal_validation.csv','cluster_profiles_zscore.csv','clustering_metrics.txt','analysis_summary.md','data_provenance_audit.md','paper_grade_research_plan.md','clinical_deployment_plan.md','variable_dictionary.csv','clinical_review_blinded_template.csv','clinical_review_key_restricted.csv','clinical_review_sample_design.json','clinical_translation_readiness.csv','clinical_treatment_evidence_card_template.md','clinical_impact_trial_protocol_template.md']
def digest(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
    return h.hexdigest()
files={}
for name in script_names+output_names:
    p=root/name
    if p.is_file(): files[name]={'bytes':p.stat().st_size,'sha256':digest(p)}
manifest={'generated_at':datetime.now().astimezone().isoformat(timespec='seconds'),'python':platform.python_version(),'platform':platform.platform(),'seed_policy':{'main_kmeans':'11-15','seed_stability':'101-110','subsampling':'800-819','silhouette_sample':2026},'data_source':{'hosts':['192.168.10.183','192.168.10.194'],'port':32121,'replicaSet':'DGXMED','authentication_databases':{'SmartCare':'SmartCare','DataCenter':'DataCenter','icu_sepsis_dgx':'SmartCare'},'databases':['SmartCare','DataCenter','icu_sepsis_dgx']},'files':files}
(root/'run_manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('manifest entries',len(files),'SHA-256')




