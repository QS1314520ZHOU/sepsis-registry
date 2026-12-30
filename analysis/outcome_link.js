const reg=globalThis.MONGO_REGISTRY, sc=globalThis.MONGO_SMARTCARE;
const ps=reg.cohort.find({}).toArray().sort((a,b)=>{
  const ta=a.icuAdmissionTime?new Date(a.icuAdmissionTime).getTime():0;
  const tb=b.icuAdmissionTime?new Date(b.icuAdmissionTime).getTime():0;
  if(ta!==tb) return ta-tb;
  return String(a.patientId||'').localeCompare(String(b.patientId||''));
});
const ids=ps.map(p=>ObjectId(p.patientId));
const docs=new Map(sc.patient.find({_id:{$in:ids}},{_id:1,dischargedType:1,status:1,gender:1}).toArray().map(x=>[x._id.toString(),x]));
const DEAD=new Set(['死亡','非医嘱','病亡','dead','death','expired']);
function isDead(t){if(t==null)return false;const s=String(t).replace(/\s+/g,'').toLowerCase();for(const k of DEAD){if(s.includes(k)||s===k)return true;}return false;}
const out=[];
for(let i=0;i<ps.length;i++){
  const p=ps[i],d=docs.get(p.patientId);
  const known=!!(d&&d.status==='discharged'&&d.dischargedType!=null&&d.dischargedType!=='');
  const dead=known&&isDead(d.dischargedType);
  let los='';
  if(p.icuAdmissionTime&&p.icuDischargeTime)los=(new Date(p.icuDischargeTime)-new Date(p.icuAdmissionTime))/36e5;
  out.push({research_id:i+1,hospital_death:known?(dead?1:0):null,outcome_known:known?1:0,discharge_category:d?d.dischargedType:'unknown',gender:d?d.gender:'',icu_los_hours:Number.isFinite(los)?los:''});
}
print(EJSON.stringify(out));
