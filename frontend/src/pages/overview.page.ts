import { Component, OnInit } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ApiService, CohortPatient } from '../shared/api.service';
import { DatePipe, NgIf, NgFor } from '@angular/common';
import { cohortSource, patientStatus, shortList, fmtNum } from '../shared/format';

@Component({
  selector: 'app-overview',
  standalone: true,
  imports: [RouterLink, DatePipe, NgIf, NgFor],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">专病数据库</p>
        <h1>队列总览</h1>
        <p class="sub">脓毒症患者入组概况 · 数据来自院内业务库与接口中心</p>
      </div>
      <button class="primary" (click)="runEtl()" [disabled]="running">
        {{ running ? '正在抽取队列和明细…' : '重建队列并提取明细' }}
      </button>
    </div>

    <p class="error" *ngIf="error">{{ error }}</p>
    <p class="hint" *ngIf="runResult">{{ runResult }}</p>

    <div class="metrics">
      <div class="metric">
        <small>入组患者</small>
        <strong class="num">{{ stats['cohort'] != null ? fmt(stats['cohort']) : '—' }}</strong>
        <span>队列总人数</span>
      </div>
      <div class="metric">
        <small>脓毒性休克</small>
        <strong class="num">{{ stats['shock'] != null ? fmt(stats['shock']) : '—' }}</strong>
        <span>诊断标签命中</span>
      </div>
      <div class="metric">
        <small>检验数据点</small>
        <strong class="num">{{ stats['labs'] != null ? fmt(stats['labs']) : '—' }}</strong>
        <span>乳酸、血常规等关键项</span>
      </div>
      <div class="metric">
        <small>抗菌药执行</small>
        <strong class="num">{{ stats['abx'] != null ? fmt(stats['abx']) : '—' }}</strong>
        <span>给药记录条数</span>
      </div>
      <div class="metric">
        <small>发作事件</small>
        <strong class="num">{{ stats['episodes'] != null ? fmt(stats['episodes']) : '—' }}</strong>
        <span>每人一条</span>
      </div>
    </div>

    <div class="grid-2">
      <section class="card">
        <h2>最近入组</h2>
        <p class="hint">按入组时间倒序 · 点击行查看患者详情</p>
        <div class="tablewrap">
          <table>
            <thead>
              <tr>
                <th>床号</th>
                <th>姓名</th>
                <th>住院号</th>
                <th>入科时间</th>
                <th>入组依据</th>
                <th>主要诊断</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let p of recent" class="rowlink" (click)="go(p)">
                <td>{{ p.bed || '—' }}</td>
                <td><strong>{{ p.name || '—' }}</strong></td>
                <td class="num">{{ p.mrn || '—' }}</td>
                <td>{{ p.icuAdmissionTime | date: 'MM-dd HH:mm' }}</td>
                <td><span class="tag info">{{ sourceLabel(p.cohortSource) }}</span></td>
                <td class="small muted" [title]="primaryDx(p)">{{ primaryDx(p) }}</td>
                <td>
                  <span class="tag"
                        [class.normal]="p.status === 'invalid' || p.status === 'admitted' || p.status === 'active'"
                        [class.warning]="p.status === 'wait_discharged'"
                        [class.muted]="p.status === 'discharged'">
                    {{ statusLabel(p.status) }}
                  </span>
                </td>
              </tr>
              <tr *ngIf="!recent.length">
                <td colspan="7" class="empty">暂无数据，请先点击右上角「重建队列」</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="card">
        <h2>入组构成</h2>
        <p class="hint">双通道入组：ICD 编码 + 诊断标签</p>
        <div class="kv" style="margin-top:12px">
          <dt>ICD 编码入组</dt>
          <dd><strong class="num">{{ fmt(stats['icd']) }}</strong> 人</dd>
          <dt>诊断标签入组</dt>
          <dd><strong class="num">{{ fmt(stats['diagnosisLabel']) }}</strong> 人</dd>
          <dt>发作事件</dt>
          <dd><strong class="num">{{ fmt(stats['episodes']) }}</strong> 条</dd>
          <dt>结局记录</dt>
          <dd><strong class="num">{{ fmt(stats['outcomes']) }}</strong> 条</dd>
          <dt>集束化判定</dt>
          <dd>
            <strong class="num">{{ fmt(stats['bundles']) }}</strong>
            <span class="muted small" *ngIf="!stats['bundles']"> · 判定引擎待接入</span>
          </dd>
        </div>
        <div style="margin-top:16px">
          <a class="btn" routerLink="/roster">进入患者名册 →</a>
        </div>
      </section>
    </div>
  `,
})
export class OverviewPage implements OnInit {
  stats: Record<string, number> = {};
  recent: CohortPatient[] = [];
  running = false;
  error = '';
  runResult = '';

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.reload();
  }

  reload(): void {
    this.api.etlStats().subscribe({
      next: s => {
        this.stats = { ...this.stats, ...s };
        this.error = '';
      },
      error: e => (this.error = '加载统计失败：' + (e?.error?.message || e?.message || e)),
    });
    this.api.cohortStats().subscribe({
      next: s => { this.stats = { ...this.stats, ...s }; },
      error: () => undefined,
    });
    this.api.cohortList(undefined, undefined, 0, 8).subscribe({
      next: r => (this.recent = r.items || []),
      error: () => (this.recent = []),
    });
  }

  runEtl(): void {
    this.running = true;
    this.error = '';
    this.runResult = '';
    this.api.runEtl().subscribe({
      next: result => {
        this.running = false;
        const details = result.details;
        this.runResult = `队列 ${result.cohort.patients} 人；已处理 ${details.patients} 人，生成发作 ${details.episodes} 条、命中检验 ${details.labPatients} 人、命中抗菌药 ${details.abxPatients} 人、结局 ${details.outcomes} 条。`;
        this.reload();
      },
      error: e => {
        this.running = false;
        this.error = '重建失败：' + (e?.error?.message || e?.message || e);
      },
    });
  }

  go(p: CohortPatient): void {
    window.location.href = '/patients/' + p.patientId;
  }

  sourceLabel(s?: string): string {
    return cohortSource(s);
  }

  statusLabel(s?: string): string {
    return patientStatus(s);
  }

  /** 主要诊断：从 demographics.admissionDiagnosis 取前 2 项 */
  primaryDx(p: CohortPatient): string {
    const d = p.demographics as { admissionDiagnosis?: string } | undefined;
    return shortList(d?.admissionDiagnosis, 2);
  }

  fmt(n?: number): string {
    return fmtNum(n);
  }
}
