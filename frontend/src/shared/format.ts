/**
 * 展示层格式化：中文标签、药名/诊断清洗、状态翻译。
 * 只负责「给人看」的文本，不改数据本身。
 */

/** 去掉院内药品名前缀符号：● ▲ ◆ * 空格，以及尾部规格/用法残留 */
export function cleanDrugName(name?: string | null): string {
  if (!name) return '';
  let s = String(name).trim();
  // 去掉开头的标记符号（可多个）
  s = s.replace(/^[●▲◆■□★☆*\s]+/, '');
  // 截断常见用法尾巴：静滴 q8h 07,13,23[住院部药房]
  s = s.replace(/\s+(静滴|静注|泵入|口服|雾化|外用|滴眼).*$/i, '');
  s = s.replace(/\s+q\d+h.*$/i, '');
  s = s.replace(/\s*\[.*?\]\s*$/, '');
  // 截断规格尾巴：(美平)粉针6.000支 里保留通用名部分
  return s.trim();
}

/** 取药品通用名（去掉商品名括号与剂型尾巴的粗略版） */
export function drugGeneric(name?: string | null): string {
  const s = cleanDrugName(name);
  // 「美罗培南(美平)粉针」→「美罗培南」
  const m = s.match(/^([^\(（]{2,20})[\(（]/);
  if (m) return m[1].trim();
  // 「注射用美罗培南粉针1.000g」→「美罗培南」
  const m2 = s.match(/(?:注射用|粉针)?([一-龥A-Za-z]{2,12}(?:培南|西林|沙星|环素|霉素|唑胺|拉宁|坦|菌素|康唑|芬净))/);
  if (m2) return m2[1];
  return s;
}

/** 「|」拼接的诊断/列表 → 数组（去空） */
export function splitList(v?: string | string[] | null): string[] {
  if (v == null) return [];
  if (Array.isArray(v)) return v.map(x => String(x).trim()).filter(Boolean);
  return String(v).split(/[|｜]/).map(x => x.trim()).filter(Boolean);
}

/** 诊断列表截断展示：前 n 项 + 「等 N 项」 */
export function shortList(v?: string | string[] | null, n = 3): string {
  const arr = splitList(v);
  if (!arr.length) return '—';
  if (arr.length <= n) return arr.join('、');
  return arr.slice(0, n).join('、') + ` 等 ${arr.length} 项`;
}

/** 检验项目 code → 中文名 */
const LAB_NAMES: Record<string, string> = {
  LAC: '乳酸', LAC1: '乳酸', 'lactate': '乳酸',
  WBC: '白细胞', '白细胞': '白细胞',
  PCT: '降钙素原', PCT1: '降钙素原', '降钙素原': '降钙素原',
  PLT: '血小板', '血小板': '血小板',
  CRP: 'C反应蛋白', sCRP: '超敏C反应蛋白', 'C反应蛋白': 'C反应蛋白',
  TBIL: '总胆红素', DBIL: '直接胆红素', IBIL: '间接胆红素',
  SCL: '肌酐', sCr: '肌酐', cr: '肌酐', CREA: '肌酐', '肌酐': '肌酐',
  LDH: '乳酸脱氢酶',
  MPV: '平均血小板体积', PDW: '血小板分布宽度', 'P-LCR': '大血小板比率',
  HBP: '肝素结合蛋白',
};

export function labLabel(code?: string | null, name?: string | null): string {
  if (name && name.trim()) return name.trim();
  if (!code) return '—';
  return LAB_NAMES[code] || LAB_NAMES[code.toUpperCase()] || code;
}

/** 状态码 → 中文（与 SmartCare.patient.status 对齐） */
export function patientStatus(s?: string | null): string {
  switch (s) {
    case 'invalid':
    case 'active':
    case 'admitted':
      return '在科';
    case 'wait_discharged':
      return '待出科';
    case 'discharged':
      return '已出科';
    case 'pending_review':
      return '待复核';
    case 'confirmed':
      return '已确认';
    case 'suspected':
      return '疑似';
    default:
      return s || '—';
  }
}

export function cohortSource(s?: string | null): string {
  switch (s) {
    case 'icd': return 'ICD 编码';
    case 'diagnosis_label': return '诊断标签';
    case 'clinical_sepsis3': return '临床标准';
    default: return s || '—';
  }
}

export function confirmStatus(s?: string | null): string {
  switch (s) {
    case 'pending_review': return '待复核';
    case 'confirmed': return '已确认';
    case 'suspected': return '疑似';
    case 'rejected': return '已排除';
    default: return s || '—';
  }
}

export function bundleState(s?: string | null): string {
  switch (s) {
    case 'met': return '达标';
    case 'not_met': return '未达标';
    case 'in_progress': return '进行中';
    case 'unknown': return '无法判定';
    default: return s || '—';
  }
}

export function matchMethod(s?: string | null): string {
  switch (s) {
    case 'dictionary': return '药品字典';
    case 'keyword': return '关键词';
    default: return s || '—';
  }
}

/** 数据库集合名 → 中文 */
export function collLabel(c?: string | null): string {
  if (!c) return '—';
  if (c.includes('EXAM_ITEM')) return '检验明细表';
  if (c.includes('drugExe')) return '执行用药';
  if (c.includes('patient')) return '患者主索引';
  if (c.includes('VI_ICU_ZYYZ')) return '医嘱表';
  return c;
}

/** 数字格式化：千分位 */
export function fmtNum(n?: number | null): string {
  if (n == null || Number.isNaN(n)) return '—';
  return n.toLocaleString('zh-CN');
}

/** 小时数 → 「3.5 小时」 */
export function fmtHours(h?: number | null): string {
  if (h == null) return '—';
  return `${h.toFixed(1)} 小时`;
}
