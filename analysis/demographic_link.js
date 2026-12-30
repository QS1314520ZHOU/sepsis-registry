const reg=globalThis.MONGO_REGISTRY, sc=globalThis.MONGO_SMARTCARE;
const ps=reg.cohort.find({}).toArray().sort((a,b)=>{
  const ta=a.icuAdmissionTime?new Date(a.icuAdmissionTime).getTime():0;
  const tb=b.icuAdmissionTime?new Date(b.icuAdmissionTime).getTime():0;
  if(ta!==tb) return ta-tb;
  return String(a.patientId||'').localeCompare(String(b.patientId||''));
});
const ids=ps.map(p=>ObjectId(p.patientId));
const docs=new Map(sc.patient.find({_id:{$in:ids}},{_id:1,birthday:1,gender:1}).toArray().map(x=>[x._id.toString(),x]));
const out=[];
for(let i=0;i<ps.length;i++){
  const p=ps[i],d=docs.get(p.patientId);
  let age=null;
  if(d&&d.birthday&&p.icuAdmissionTime){
    const a=(new Date(p.icuAdmissionTime)-new Date(d.birthday))/(365.2425*864e5);
    if(Number.isFinite(a)&&a>=0&&a<=110) age=a;
  }
  let year=null;
  if(p.icuAdmissionTime){
    const dt=new Date(p.icuAdmissionTime);
    year=new Date(dt.getTime()+8*3600*1000).getUTCFullYear();
  }
  let male=null;
  if(d&&d.gender!=null&&String(d.gender).trim()!==''){
    const g=String(d.gender).trim().toLowerCase();
    male=(String(d.gender).includes('男')||g==='m'||g==='male')?1:0;
  }
  out.push({research_id:i+1,cohort_source:p.cohortSource,age_years:age,male,icu_admission_year:year});
}
print(EJSON.stringify(out));
