const reg=globalThis.MONGO_REGISTRY, sc=globalThis.MONGO_SMARTCARE, dc=globalThis.MONGO_DATACENTER;
const patients=reg.cohort.find({}).toArray().sort((a,b)=>{
  const ta=a.icuAdmissionTime?new Date(a.icuAdmissionTime).getTime():0;
  const tb=b.icuAdmissionTime?new Date(b.icuAdmissionTime).getTime():0;
  if(ta!==tb) return ta-tb;
  return String(a.patientId||'').localeCompare(String(b.patientId||''));
});
const byPid=new Map(), byHis=new Map(), rows=[]; let sid=0;
for(const p of patients){sid++; const e=reg.episode.find({patientId:p.patientId}).sort({t0:1}).limit(1).toArray()[0]; const t0=e&&e.t0?new Date(e.t0):null; const x={sid,patientId:p.patientId,hisPid:p.hisPid,t0,features:{}}; byPid.set(p.patientId,x); if(p.hisPid)byHis.set(p.hisPid,x); rows.push(x);}
const vars={HR:["param_HR"],RR:["param_resp","param_HuXiPinLv"],MAP:["param_nibp_m"],SpO2:["param_spo2"],FiO2:["param_FiO2"],PEEP:["param_vent_peep"]};
const bins=[[0,6,"0_6h"],[6,24,"6_24h"],[24,48,"24_48h"],[48,72,"48_72h"]];
function add(x,v,h,val,time,source){if(!x.t0||!Number.isFinite(h)||h<0||h>=72||!Number.isFinite(val)||!time)return;const b=bins.find(z=>h>=z[0]&&h<z[1]);if(!b)return;const k=v+"_"+b[2];if(!x.features[k])x.features[k]=[];x.features[k].push({val,time:new Date(time),source});}
const ids=[...byPid.keys()];
sc.bedside.find({pid:{$in:ids},code:{$in:Object.values(vars).flat()},valid:{$ne:false}}).forEach(d=>{const x=byPid.get(d.pid);if(!x||!x.t0||!d.time)return;const v=Object.keys(vars).find(k=>vars[k].includes(d.code));if(!v)return;const raw=d.strVal;const m=String(raw??"").replace(/,/g,"").match(/[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?/);if(m)add(x,v,(new Date(d.time)-x.t0)/36e5,Number(m[0]),d.time,"bedside");});
const labRules=[[/^(LAC|LAC1|LACTATE)$/i,"Lactate"],[/^(WBC|白细胞计数|白细胞)$/i,"WBC"],[/^(PLT|血小板总数|血小板计数)$/i,"Platelet"],[/^(CREA|SCr|cr)$/i,"Creatinine"],[/^(TBIL|总胆红素)$/i,"Bilirubin"],[/^(PCT1|降钙素原)$/i,"PCT"],[/^(CRP|sCRP)$/i,"CRP"],[/^(PH)$/i,"pH"]];
const his=[...byHis.keys()];
reg.lab_series.find({patientId:{$in:ids}}).forEach(d=>{const x=byPid.get(d.patientId);if(!x||!x.t0||!d.eventTime)return;const key=String(d.itemCode||d.itemName||"");const rule=labRules.find(r=>r[0].test(key));if(!rule)return;const raw=d.value!=null?d.value:d.result;const val=parseFloat(String(raw??"").replace(/,/g,""));if(Number.isFinite(val))add(x,rule[1],(new Date(d.eventTime)-x.t0)/36e5,val,d.eventTime,"registry");});
for(const coll of ["VI_ICU_EXAM_ITEM","VI_ICU_EXAM_ITEM_20261116"]){dc.getCollection(coll).find({hisPid:{$in:his}}).forEach(d=>{const x=byHis.get(d.hisPid);if(!x||!x.t0||!d.authTime)return;const key=d.itemCode||d.itemName||"";const rule=labRules.find(r=>r[0].test(key));if(!rule)return;const m=String(d.result??"").replace(/,/g,"").match(/[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?/);if(m)add(x,rule[1],(new Date(d.authTime)-x.t0)/36e5,Number(m[0]),d.authTime,coll);});}
const out=[];for(const x of rows){const r={research_id:x.sid},allByVar={};for(const v of [...Object.keys(vars),...labRules.map(x=>x[1])]){allByVar[v]=[];for(const b of bins){const a=x.features[v+"_"+b[2]]||[],dedup=new Map();for(const z of a){const key=Math.floor(z.time.getTime()/60000)+"|"+z.val.toPrecision(6),old=dedup.get(key);if(!old||z.source==="registry")dedup.set(key,z);}const points=[...dedup.values()],vals=points.map(z=>z.val);allByVar[v].push(...(b[0]<24?points:[]));r[v+"_"+b[2]+"_n"]=vals.length;r[v+"_"+b[2]+"_mean"]=vals.length?vals.reduce((s,z)=>s+z,0)/vals.length:"";r[v+"_"+b[2]+"_min"]=vals.length?Math.min(...vals):"";r[v+"_"+b[2]+"_max"]=vals.length?Math.max(...vals):"";}const vals=allByVar[v].map(z=>z.val);r[v+"_0_24h_n"]=vals.length;r[v+"_0_24h_mean"]=vals.length?vals.reduce((s,z)=>s+z,0)/vals.length:"";r[v+"_0_24h_min"]=vals.length?Math.min(...vals):"";r[v+"_0_24h_max"]=vals.length?Math.max(...vals):"";}out.push(r);}
print(EJSON.stringify({cohort:patients.length,withT0:rows.filter(x=>x.t0).length,featureRows:out}));



