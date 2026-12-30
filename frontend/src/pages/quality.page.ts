import { Component, OnInit } from '@angular/core';
import { ApiService } from '../shared/api.service';
import { NgIf, NgFor } from '@angular/common';
import { fmtNum } from '../shared/format';

@Component({
  selector: 'app-quality',
  standalone: true,
  imports: [NgIf, NgFor],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">数据质量</p>
        <h1>数据质量</h1>
      </div>
      <button (click)="load()">刷新</button>
    </div>

    <p class="error" *ngIf="error">{{ error }}</p>

    <div class="metrics">
      <div class="metric">
        <small>入组患者</small>
        <strong class="num">{{ fmt(stats['cohort']) }}</strong>
        <span>覆盖率分母</span>
      </div>
      <div class="metric">
        <small>发作事件</small>
        <strong class="num">{{ fmt(stats['episodes']) }}</strong>
        <span>{{ pct(stats['episodes'], stats['cohort']) }} 覆盖</span>
      </div>
      <div class="metric">
        <small>检验数据点</small>
        <strong class="num">{{ fmt(stats['labs']) }}</strong>
        <span>关键检验记录总数</span>
      </div>
      <div class="metric">
        <small>抗菌药记录</small>
        <strong class="num">{{ fmt(stats['abx']) }}</strong>
        <span>给药执行总数</span>
      </div>
      <div class="metric">
        <small>结局记录</small>
        <strong class="num">{{ fmt(stats['outcomes']) }}</strong>
        <span>{{ pct(stats['outcomes'], stats['cohort']) }} 覆盖</span>
      </div>
    </div>

    <div class="grid-2">
      <section class="card">
        <h2>数据域覆盖</h2>
        <div class="tablewrap">
          <table>
            <thead>
              <tr>
                <th>数据域</th>
                <th>内容说明</th>
                <th class="num">记录数</th>
                <th>覆盖 / 状态</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let row of matrix">
                <td><strong>{{ row.name }}</strong></td>
                <td class="muted small">{{ row.desc }}</td>
                <td class="num">{{ fmt(row.count) }}</td>
                <td>
                  <span class="bar" *ngIf="row.ratio !== null"><i [style.width.%]="(row.ratio || 0) * 100"></i></span>
                  <span class="muted small num" style="margin-left:6px" *ngIf="row.ratio !== null">
                    {{ ((row.ratio || 0) * 100).toFixed(1) }}%
                  </span>
                  <span class="tag muted" *ngIf="row.ratio === null">按记录数</span>
                  <span class="tag" style="margin-left:8px"
                        [class.danger]="row.warn"
                        [class.normal]="!row.warn">
                    {{ row.warn ? '待补齐' : '正常' }}
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="card">
        <h2>待关注问题</h2>
        <div class="kv" style="margin-top:8px">
          <dt>休克标签</dt>
          <dd><span class="tag warning">{{ fmt(stats['shock']) }}</span> 人已标</dd>
          <dt>集束化判定</dt>
          <dd>
            <span class="tag" [class.danger]="!stats['bundles']" [class.normal]="!!stats['bundles']">
              {{ fmt(stats['bundles']) }}
            </span>
            <span class="muted small" *ngIf="!stats['bundles']"> · 判定引擎尚未接入</span>
          </dd>
          <dt>检验覆盖</dt>
          <dd>
            <span class="tag" [class.warning]="(stats['labs'] || 0) < 10000" [class.normal]="(stats['labs'] || 0) >= 10000">
              {{ fmt(stats['labs']) }} 点
            </span>
          </dd>
          <dt>抽样无院内号</dt>
          <dd>
            <span class="tag muted">{{ noHis }} / {{ sampleSize }}</span>
            <span class="muted small"> （最近 100 人）</span>
          </dd>
        </div>
        <p class="muted small" style="margin-top:14px">
          检验数据来自接口中心的历史快照与增量表；某次住院查不到检验，不代表当时没有做，可能是快照时间范围未覆盖。
        </p>
      </section>
    </div>
  `,
})
export class QualityPage implements OnInit {
  stats: Record<string, number> = {};
  noHis = 0;
  sampleSize = 0;
  error = '';

  get matrix(): { name: string; desc: string; count: number; ratio: number | null; warn: boolean }[] {
    const c = this.stats['cohort'] || 0;
    const ep = this.stats['episodes'] || 0;
    const oc = this.stats['outcomes'] || 0;
    const bx = this.stats['bundles'] || 0;
    return [
      { name: '患者队列', desc: '入组患者主索引', count: c, ratio: 1, warn: c === 0 },
      { name: '发作事件', desc: '每位患者的脓毒症发作记录', count: ep, ratio: c ? ep / c : 0, warn: ep < c },
      { name: '检验时序', desc: '乳酸、血常规、PCT 等关键检验', count: this.stats['labs'] || 0, ratio: null, warn: (this.stats['labs'] || 0) === 0 },
      { name: '抗菌药物', desc: '给药执行记录（含分级与识别方式）', count: this.stats['abx'] || 0, ratio: null, warn: (this.stats['abx'] || 0) === 0 },
      { name: '临床结局', desc: '住院时长、转归', count: oc, ratio: c ? oc / c : 0, warn: oc < c },
      { name: '集束化判定', desc: '1 / 3 / 6 小时窗口达标情况', count: bx, ratio: null, warn: bx === 0 },
    ];
  }

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.api.etlStats().subscribe({
      next: s => {
        this.stats = s;
        this.error = '';
      },
      error: e => (this.error = '加载失败：' + (e?.error?.message || e?.message || e)),
    });
    this.api.cohortList(undefined, undefined, 0, 100).subscribe({
      next: r => {
        this.sampleSize = (r.items || []).length;
        this.noHis = (r.items || []).filter(p => !p.hisPid).length;
      },
      error: () => undefined,
    });
  }

  pct(a?: number, b?: number): string {
    if (!b) return '—';
    return (((a || 0) / b) * 100).toFixed(1) + '%';
  }

  fmt(n?: number): string {
    return fmtNum(n);
  }
}
