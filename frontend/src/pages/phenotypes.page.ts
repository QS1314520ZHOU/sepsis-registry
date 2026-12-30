import { Component, OnInit } from '@angular/core';
import { DatePipe, NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';

interface ClusterSize { cluster: number; patients: number; }
interface Assignment { patientId: string; cluster: number; t0?: string | Date; features?: Record<string, number | null>; }
interface PhenotypeRun {
  runId: string; createdAt: string | Date; k: number; cohortPatients: number; adultPatients: number;
  eligiblePatients: number; excludedAdults: number; inertia: number; clusterSizes: ClusterSize[];
  kMetrics: { k: number; inertia: number; clusterSizes: ClusterSize[] }[];
  clusterProfiles: { cluster: number; features: Record<string, number | null> }[];
  featureDefinition: string[]; method: string; clinicalStatus: string; assignments: Assignment[];
  modelVersion?: string; modelHash?: string; selectedSeed?: number;
}

@Component({
  selector: 'app-phenotypes',
  standalone: true,
  imports: [NgFor, NgIf, FormsModule, DatePipe],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">科研分析</p>
        <h1>K-means 动态分型</h1>
      </div>
      <div style="display:flex; gap:8px; align-items:center">
        <label for="cluster-k">K 值</label>
        <select id="cluster-k" [(ngModel)]="k">
          <option *ngFor="let n of ks" [ngValue]="n">{{ n }}</option>
        </select>
        <button class="primary" (click)="run()" [disabled]="running">{{ running ? '正在计算…' : '运行分型' }}</button>
      </div>
    </div>

    <section class="card" style="margin-bottom:14px; border-left:4px solid #d97706">
      <div style="display:flex; gap:12px; align-items:flex-start">
        <strong class="tag warn">临床准入：未开放</strong>
        <div>
          <strong>当前结果仅供科研分析，不得用于选择或调整治疗。</strong>
          <p class="hint" style="margin:6px 0 0">尚未经过临床验证，不用于治疗决策。</p>
        </div>
      </div>
    </section>

    <p class="error" *ngIf="error">{{ error }}</p>
    <p class="muted small" *ngIf="running">计算中…</p>

    <section class="card" *ngIf="result">
      <div style="display:flex; justify-content:space-between; gap:16px; flex-wrap:wrap; align-items:flex-start">
        <div>
          <h2>本次分型结果</h2>
          <p class="hint">运行时间：{{ result.createdAt | date:'yyyy-MM-dd HH:mm:ss' }} · K={{ result.k }} · 惯性 {{ result.inertia }}</p>
          <p class="muted small" *ngIf="result.modelHash">模型 {{ result.modelVersion }} · seed={{ result.selectedSeed }} · SHA-256 {{ result.modelHash }}</p>
          <p class="tag warn">{{ result.clinicalStatus }}</p>
        </div>
        <div style="display:flex; gap:8px">
          <button (click)="downloadAssignments()">{{ exporting ? '导出中…' : '下载分型 CSV' }}</button>
          <button (click)="loadLatest()" [disabled]="running">刷新最近结果</button>
        </div>
      </div>
      <div class="metrics" style="margin-top:14px">
        <div class="metric"><small>队列患者</small><strong class="num">{{ result.cohortPatients }}</strong><span>当前队列总人数</span></div>
        <div class="metric"><small>成人患者</small><strong class="num">{{ result.adultPatients }}</strong><span>按年龄 ≥18 岁</span></div>
        <div class="metric"><small>符合分型条件</small><strong class="num">{{ result.eligiblePatients }}</strong><span>满足观测数和时间窗要求</span></div>
        <div class="metric"><small>未纳入聚类</small><strong class="num">{{ result.excludedAdults }}</strong><span>成人但数据不足或缺少 T0</span></div>
      </div>

      <h3 style="margin-top:20px">分型人数</h3>
      <div class="pill-row">
        <span class="tag info" *ngFor="let c of result.clusterSizes">表型 {{ c.cluster }}：<strong>{{ c.patients }}</strong> 人</span>
      </div>

      <h3 style="margin-top:20px">各表型生命体征均值</h3>
      <p class="hint">展示聚类输入中的原始观测均值；缺失窗口不参与该格均值。</p>
      <div style="overflow:auto">
        <table>
          <thead><tr><th>表型</th><th>指标</th><th>0–6 小时</th><th>6–24 小时</th><th>24–48 小时</th><th>48–72 小时</th></tr></thead>
          <tbody><ng-container *ngFor="let p of result.clusterProfiles"><tr *ngFor="let v of vitals; let first = first">
            <td *ngIf="first" [attr.rowspan]="vitals.length">表型 {{ p.cluster }}</td>
            <td>{{ v.label }}</td>
            <td *ngFor="let w of windows">{{ profileValue(p, v.key, w) }}</td>
          </tr></ng-container></tbody>
        </table>
      </div>

      <h3 style="margin-top:20px">K 值比较</h3>
      <div style="overflow:auto">
        <table><thead><tr><th>K</th><th>惯性</th><th>各类人数</th></tr></thead>
          <tbody><tr *ngFor="let m of result.kMetrics">
            <td>{{ m.k }}</td><td>{{ m.inertia }}</td>
            <td>{{ sizeText(m.clusterSizes) }}</td>
          </tr></tbody>
        </table>
      </div>

      <div style="display:flex; gap:12px; align-items:center; margin-top:20px; flex-wrap:wrap">
        <h3 style="margin:0">患者分型</h3>
        <label>筛选表型
          <select [(ngModel)]="filterCluster">
            <option [ngValue]="0">全部</option>
            <option *ngFor="let c of result.clusterSizes" [ngValue]="c.cluster">表型 {{ c.cluster }}</option>
          </select>
        </label>
        <span class="muted small">{{ filteredAssignments.length }} 人</span>
      </div>
      <div style="overflow:auto; max-height:520px; margin-top:10px">
        <table>
          <thead><tr><th>患者_id</th><th>表型</th><th>T0</th></tr></thead>
          <tbody><tr *ngFor="let a of filteredAssignments">
            <td>{{ a.patientId }}</td><td>表型 {{ a.cluster }}</td><td>{{ a.t0 | date:'yyyy-MM-dd HH:mm' }}</td>
          </tr></tbody>
        </table>
      </div>
    </section>

    <section class="card" *ngIf="!result && !running">
      <h2>尚无在线分型结果</h2>
    </section>

    <section class="card" style="margin-top:14px">
      <h2>特征和纳入规则</h2>
      <p class="hint">HR、RR、MAP、SpO₂；0–6、6–24、24–48、48–72 小时。</p>
    </section>
  `,
})
export class PhenotypesPage implements OnInit {
  ks = [2, 3, 4, 5, 6];
  windows = ['0_6h', '6_24h', '24_48h', '48_72h'];
  vitals = [
    { key: 'HR', label: '心率' }, { key: 'RR', label: '呼吸频率' },
    { key: 'MAP', label: '平均动脉压' }, { key: 'SpO2', label: '血氧饱和度' },
  ];
  k = 2;
  filterCluster = 0;
  result: PhenotypeRun | null = null;
  running = false;
  exporting = false;
  error = '';

  ngOnInit(): void { this.loadLatest(); }

  get filteredAssignments(): Assignment[] {
    const rows = this.result?.assignments || [];
    return this.filterCluster ? rows.filter(x => x.cluster === this.filterCluster) : rows;
  }

  sizeText(sizes: ClusterSize[]): string { return sizes.map(s => `表型${s.cluster} ${s.patients}人`).join(' · '); }
  profileValue(profile: { features: Record<string, number | null> }, vital: string, window: string): string {
    const value = profile.features?.[`${vital}_${window}_mean`];
    return value == null ? '—' : String(value);
  }

  loadLatest(): void {
    fetch('/api/phenotypes/latest').then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
      .then((d: PhenotypeRun) => { this.result = d?.runId ? d : null; if (this.result) this.k = this.result.k; this.error = ''; })
      .catch(e => this.error = '读取最近分型结果失败：' + (e?.message || e));
  }

  run(): void {
    this.running = true; this.error = '';
    fetch(`/api/phenotypes/run?k=${this.k}`, { method: 'POST' })
      .then(r => r.json().then(d => { if (!r.ok) throw new Error(d?.message || d?.error || `HTTP ${r.status}`); return d; }))
      .then((d: PhenotypeRun) => { this.result = d; this.filterCluster = 0; })
      .catch(e => this.error = '分型失败：' + (e?.message || e))
      .finally(() => this.running = false);
  }

  downloadAssignments(): void {
    if (!this.result || this.exporting) return;
    this.exporting = true;
    this.error = '';
    fetch('/api/phenotypes/latest?withFeatures=true')
      .then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
      .then((full: PhenotypeRun) => {
        const fields = full.featureDefinition || this.result?.featureDefinition || [];
        const headers = ['患者_id', '表型编号', 'T0', ...fields];
        const esc = (v: unknown) => {
          const s = String(v ?? '');
          return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
        };
        const rows = (full.assignments || []).map(a => [
          a.patientId, a.cluster, a.t0 || '', ...fields.map(f => a.features?.[f] ?? ''),
        ]);
        const csv = String.fromCharCode(0xFEFF) + [headers, ...rows].map(r => r.map(esc).join(',')).join('\n');
        const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
        const link = document.createElement('a');
        link.href = url;
        link.download = `脓毒症_K${this.result!.k}_分型结果.csv`;
        link.click();
        URL.revokeObjectURL(url);
      })
      .catch(e => (this.error = '导出分型 CSV 失败：' + (e?.message || e)))
      .finally(() => (this.exporting = false));
  }
}
