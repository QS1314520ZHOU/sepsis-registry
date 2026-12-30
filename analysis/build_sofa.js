const reg=globalThis.MONGO_REGISTRY, sc=globalThis.MONGO_SMARTCARE;
const ps=reg.cohort.find({}).toArray().sort((a,b)=>{
  const ta=a.icuAdmissionTime?new Date(a.icuAdmissionTime).getTime():0;
  const tb=b.icuAdmissionTime?new Date(b.icuAdmissionTime).getTime():0;
  if(ta!==tb) return ta-tb;
  return String(a.patientId||'').localeCompare(String(b.patientId||''));
});
const byPid=new Map();
let i=0;
for(const p of ps){
  i++;
  const e=reg.episode.find({patientId:p.patientId}).sort({t0:1}).limit(1).toArray()[0];
  byPid.set(p.patientId,{sid:i,t0:e&&e.t0?new Date(e.t0):null,points:[]});
}
const bins=[[0,6,'0_6h'],[6,24,'6_24h'],[24,48,'24_48h'],[48,72,'48_72h']];
const out=[];
const ids=[...byPid.keys()];
sc.score.find({pid:{$in:ids},scoreType:'sofa',valid:true}).forEach(d=>{
  const p=byPid.get(d.pid);
  if(!p||!p.t0||!d.time)return;
  const h=(new Date(d.time)-p.t0)/36e5;
  const b=bins.find(z=>h>=z[0]&&h<z[1]);
  if(!b)return;
  const f=d.sofa||{};
  const x={time:d.time,total:f.totalScore??d.total};
  for(const [a,k] of [['resp','huXi'],['plt','plt'],['bili','tbil'],['cv','xunHuan'],['renal','cr'],['gcs','gcs']]){
    const z=f[k]||{};
    x[a]=z.score??z.totalScore??null;
  }
  p.points.push({bin:b[2],x});
});
for(const p of byPid.values()){
  const r={research_id:p.sid};
  for(const b of bins){
    const arr=p.points.filter(z=>z.bin===b[2]);
    for(const k of ['total','resp','plt','bili','cv','renal','gcs']){
      const v=arr.map(z=>z.x[k]).filter(Number.isFinite);
      r[k+'_'+b[2]+'_n']=v.length;
      // clinical window SOFA: worst (max) value in window, not mean
      r[k+'_'+b[2]+'_max']=v.length?Math.max(...v):'';
      r[k+'_'+b[2]+'_mean']=v.length?v.reduce((s,x)=>s+x,0)/v.length:'';
    }
  }
  out.push(r);
}
print(EJSON.stringify({cohort_n:ps.length,rows:out,validScoreRecords:sc.score.countDocuments({pid:{$in:ids},scoreType:'sofa',valid:true})}));
