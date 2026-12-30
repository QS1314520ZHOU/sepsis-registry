import { Component, OnInit, ViewChild, ElementRef } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import {
  ApiService, CohortPatient, LabPoint, AbxRecord, SepsisEpisode, OutcomeRecord, BundleRecord,
} from '../shared/api.service';
import { DatePipe, DecimalPipe, SlicePipe, NgIf, NgFor } from '@angular/common';
import { FormsModule } from '@angular/forms';
import {
  cleanDrugName, labLabel, cohortSource, confirmStatus, patientStatus,
  matchMethod, collLabel, splitList, shortList, bundleState, fmtHours,
} from '../shared/format';

@Component({
  selector: 'app-patient-detail',
  standalone: true,
  imports: [DatePipe, DecimalPipe, SlicePipe, FormsModule, NgIf, NgFor, RouterLink],
  template: `
    <button class="backlink" (click)="back()">← 返回患者名册</button>

    <div class="pagehead">
      <div>
        <p class="eyebrow">患者详情</p>
        <h1>
          {{ patient?.name || '未知患者' }}
          <span class="muted" style="font-size:14px; font-weight:400" *ngIf="patient?.bed">
            · {{ patient?.bed }} 床
          </span>
          <span class="tag normal" style="margin-left:10px; vertical-align:middle" *ngIf="patient?.status">
            {{ statusLabel(patient!.status) }}
          </span>
        </h1>
        <p class="sub">
          住院号 {{ patient?.mrn || '—' }}
          <span *ngIf="patient?.gender"> · {{ patient?.gender }}</span>
          <span *ngIf="patient?.dept"> · {{ patient?.dept }}</span>
          <span *ngIf="patient?.icuAdmissionTime"> · 入科 {{ patient!.icuAdmissionTime! | date: 'yyyy-MM-dd HH:mm' }}</span>
        </p>
      </div>
      <span class="tag info" *ngIf="patient?.cohortSource">
        {{ sourceLabel(patient!.cohortSource) }}入组
      </span>
    </div>

    <p class="error" *ngIf="error">{{ error }}</p>
    <section class="card" *ngIf="patient && !labs.length && !abxList.length">
      <strong>该患者尚无检验和用药明细</strong>
      <p class="hint">明细需要从 SmartCare 与 DataCenter 抽取。请先运行 ETL；若抽取结果仍为 0，请检查数据质量页的来源命中统计。</p>
      <a class="btn" routerLink="/overview">前往队列总览运行 ETL</a>
    </section>

    <div class="tabs">
      <button class="tab" [class.active]="tab === 'overview'" (click)="tab = 'overview'">概览</button>
      <button class="tab" [class.active]="tab === 'labs'" (click)="switchTab('labs')">检验时序</button>
      <button class="tab" [class.active]="tab === 'abx'" (click)="switchTab('abx')">抗菌药物</button>
      <button class="tab" [class.active]="tab === 'bundle'" (click)="switchTab('bundle')">集束化</button>
      <button class="tab" [class.active]="tab === 'source'" (click)="switchTab('source')">数据来源</button>
    </div>

    <!-- ═══ 概览 ═══ -->
    <div *ngIf="tab === 'overview'" class="grid-2">
      <section class="card">
        <h2>基本信息</h2>
        <p class="hint">来自患者主索引</p>
        <dl class="kv" style="margin-top:10px">
          <dt>姓名</dt>
          <dd>{{ patient?.name || '—' }}</dd>
          <dt>性别</dt>
          <dd>{{ patient?.gender || '—' }}</dd>
          <dt>住院号</dt>
          <dd class="num">{{ patient?.mrn || '—' }}</dd>
          <dt>科室</dt>
          <dd>{{ patient?.dept || '—' }}</dd>
          <dt>入科时间</dt>
          <dd>{{ patient?.icuAdmissionTime ? (patient!.icuAdmissionTime! | date: 'yyyy-MM-dd HH:mm') : '—' }}</dd>
          <dt>出科时间</dt>
          <dd>{{ patient?.icuDischargeTime ? (patient!.icuDischargeTime! | date: 'yyyy-MM-dd HH:mm') : '—' }}</dd>
          <dt>入组依据</dt>
          <dd>{{ sourceLabel(patient?.cohortSource) }}</dd>
          <dt>脓毒症相关编码</dt>
          <dd>
            <span class="pill-row" *ngIf="icdCodes.length; else noIcd">
              <span class="tag muted" *ngFor="let c of icdCodes">{{ c }}</span>
            </span>
            <ng-template #noIcd><span class="muted">—</span></ng-template>
          </dd>
          <dt>入院诊断</dt>
          <dd>
            <div class="pill-row" *ngIf="admissionDx.length; else noDx">
              <span class="tag muted" *ngFor="let d of admissionDx.slice(0, 8)">{{ d }}</span>
              <span class="tag muted" *ngIf="admissionDx.length > 8">等 {{ admissionDx.length }} 项</span>
            </div>
            <ng-template #noDx><span class="muted">—</span></ng-template>
          </dd>
        </dl>
      </section>

      <section class="card">
        <h2>发作与结局</h2>
        <p class="hint">脓毒症发作事件 · 临床转归</p>
        <dl class="kv" style="margin-top:10px">
          <dt>识别时点 T0</dt>
          <dd>{{ episode?.t0 ? (episode!.t0! | date: 'yyyy-MM-dd HH:mm') : '—' }}</dd>
          <dt>确认状态</dt>
          <dd><span class="tag warning">{{ confirmLabel(episode?.confirmationStatus) }}</span></dd>
          <dt>脓毒性休克</dt>
          <dd>
            <span class="tag" [class.danger]="episode?.septicShock" [class.muted]="!episode?.septicShock">
              {{ episode?.septicShock ? '是' : '否 / 未标注' }}
            </span>
          </dd>
          <dt>峰值乳酸</dt>
          <dd class="num">{{ episode?.peakLactate != null ? episode!.peakLactate! + ' mmol/L' : '—' }}</dd>
          <dt>qSOFA / SOFA</dt>
          <dd class="num">
            {{ episode?.qsofa ?? '—' }} / {{ episode?.sofa ?? '—' }}
            <span class="muted small" *ngIf="episode?.qsofa == null && episode?.sofa == null">（待计算）</span>
          </dd>
          <dt>ICU 住院时长</dt>
          <dd class="num">{{ fmtH(outcome?.icuLosHours) }}</dd>
          <dt>总住院时长</dt>
          <dd class="num">{{ fmtH(outcome?.hospitalLosHours) }}</dd>
        </dl>
        <div class="metrics" style="margin-top:14px; grid-template-columns:1fr 1fr">
          <div class="metric">
            <small>检验数据点</small>
            <strong class="num">{{ labs.length }}</strong>
            <span>关键检验记录</span>
          </div>
          <div class="metric">
            <small>抗菌药执行</small>
            <strong class="num">{{ abxList.length }}</strong>
            <span>给药记录</span>
          </div>
        </div>
      </section>
    </div>

    <!-- ═══ 检验时序 ═══ -->
    <div *ngIf="tab === 'labs'">
      <div class="filterbar">
        <select [(ngModel)]="labFilter" (change)="drawChart()">
          <option value="">全部关键检验</option>
          <option *ngFor="let c of labCodes" [value]="c">{{ labName(c) }}</option>
        </select>
        <span class="muted small">{{ filteredLabs.length }} 个数据点</span>
        <span class="muted small" *ngIf="labFilter">当前：{{ labName(labFilter) }}</span>
      </div>
      <section class="card">
        <h2>检验时序趋势</h2>
        <p class="hint">按采样/审核时间排序 · 缺测不插值、不补零</p>
        <div class="chart-box">
          <canvas #chartCanvas width="900" height="220"></canvas>
        </div>
        <p class="error" *ngIf="labsError">{{ labsError }}</p>
        <p class="empty" *ngIf="!labsError && !filteredLabs.length">该患者无检验数据（可能接口快照未覆盖本次住院）</p>
      </section>
      <section class="card" style="margin-top:14px; padding:0" *ngIf="filteredLabs.length">
        <div class="tablewrap" style="max-height:360px; overflow-y:auto">
          <table>
            <thead>
              <tr>
                <th>时间</th>
                <th>检验项目</th>
                <th class="num">结果</th>
                <th>单位</th>
                <th>异常</th>
                <th>数据来源</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let l of filteredLabs | slice:0:100">
                <td class="num">{{ l.eventTime | date: 'MM-dd HH:mm' }}</td>
                <td><strong>{{ labName(l.itemCode, l.itemName) }}</strong></td>
                <td class="num"><strong>{{ l.result || '—' }}</strong></td>
                <td class="muted">{{ l.unit || '' }}</td>
                <td>
                  <span class="tag danger" *ngIf="l.flag === 'H'">偏高</span>
                  <span class="tag warning" *ngIf="l.flag === 'L'">偏低</span>
                  <span class="muted" *ngIf="!l.flag">—</span>
                </td>
                <td class="muted small">{{ collLabel(l.sourceCollection) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>

    <!-- ═══ 抗菌药物 ═══ -->
    <div *ngIf="tab === 'abx'">
      <p class="error" *ngIf="abxError">{{ abxError }}</p>
      <div class="metrics" style="grid-template-columns:repeat(4,1fr)">
        <div class="metric">
          <small>执行总次数</small>
          <strong class="num">{{ abxList.length }}</strong>
          <span>含重复给药</span>
        </div>
        <div class="metric">
          <small>特殊使用级</small>
          <strong class="num">{{ specialCount }}</strong>
          <span>碳青霉烯 / 糖肽等</span>
        </div>
        <div class="metric">
          <small>字典命中</small>
          <strong class="num">{{ dictCount }}</strong>
          <span>药品字典匹配</span>
        </div>
        <div class="metric">
          <small>关键词命中</small>
          <strong class="num">{{ kwCount }}</strong>
          <span>兜底规则匹配</span>
        </div>
      </div>
      <section class="card" style="padding:0; margin-top:14px">
        <div class="tablewrap" style="max-height:520px; overflow-y:auto">
          <table>
            <thead>
              <tr>
                <th>给药时间</th>
                <th>药品名称</th>
                <th class="num">剂量</th>
                <th>分级</th>
                <th>识别方式</th>
                <th class="num">相对 T0</th>
                <th>执行状态</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let a of abxList | slice:0:200">
                <td class="num">{{ a.startTime | date: 'MM-dd HH:mm' }}</td>
                <td>
                  <strong [title]="a.drugName">{{ drugLabel(a.drugName) }}</strong>
                  <span class="tag danger" *ngIf="a.grade === 'special'" style="margin-left:6px">特殊级</span>
                </td>
                <td class="num">{{ a.dose != null ? a.dose : '—' }} {{ a.unit || '' }}</td>
                <td><span class="tag" [class.danger]="a.grade === 'special'" [class.muted]="a.grade !== 'special'">
                  {{ a.grade === 'special' ? '特殊级' : '普通级' }}
                </span></td>
                <td>
                  <span class="tag" [class.info]="a.matchMethod === 'dictionary'" [class.warning]="a.matchMethod === 'keyword'">
                    {{ methodLabel(a.matchMethod) }}
                  </span>
                </td>
                <td class="num">
                  <span *ngIf="a.hoursFromT0 != null; else noT">
                    {{ a.hoursFromT0 >= 0 ? '+' : '' }}{{ (a.hoursFromT0 | number: '1.1-1') }} h
                  </span>
                  <ng-template #noT><span class="muted">—</span></ng-template>
                </td>
                <td class="muted">{{ execLabel(a.status) }}</td>
              </tr>
              <tr *ngIf="!abxList.length">
                <td colspan="7" class="empty">无抗菌药执行记录</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>

    <!-- ═══ 集束化 ═══ -->
    <div *ngIf="tab === 'bundle'" class="grid-3">
      <section class="card" *ngFor="let w of windows">
        <h2>{{ w.label }}</h2>
        <p class="hint" *ngIf="bundleFor(w.key); else noBundle">
          截止 {{ bundleFor(w.key)!.deadline | date: 'MM-dd HH:mm' }}
        </p>
        <ng-template #noBundle>
          <p class="hint">该窗口尚未生成判定</p>
        </ng-template>

        <div *ngIf="bundleFor(w.key) as b" style="margin-top:8px">
          <span class="tag"
                [class.normal]="b.state === 'met'"
                [class.danger]="b.state === 'not_met'"
                [class.warning]="b.state === 'in_progress'"
                [class.muted]="b.state === 'unknown'">
            {{ stateLabel(b.state) }}
          </span>
          <div style="margin-top:12px" *ngFor="let key of itemKeys(b)">
            <div style="display:flex; justify-content:space-between; padding:6px 0; border-bottom:1px solid var(--color-border)">
              <span class="small">{{ itemLabel(key, b.items![key].name) }}</span>
              <span class="tag"
                    [class.normal]="b.items![key].result === true"
                    [class.danger]="b.items![key].result === false"
                    [class.muted]="b.items![key].result == null">
                {{ b.items![key].result === true ? '达标' : b.items![key].result === false ? '未达标' : '缺数据' }}
              </span>
            </div>
            <div class="muted small" *ngIf="b.items![key].detail" style="padding-left:0; margin-top:-2px">
              {{ b.items![key].detail }}
            </div>
          </div>
          <div class="pill-row" style="margin-top:10px" *ngIf="b.failReasons?.length">
            <span class="tag danger" *ngFor="let r of b.failReasons">{{ failLabel(r) }}</span>
          </div>
        </div>

        <div *ngIf="!bundleFor(w.key)" style="margin-top:12px">
          <p class="muted small">判定项说明：</p>
          <div class="kv small" style="margin-top:6px; grid-template-columns:auto 1fr">
            <dt>乳酸测定</dt><dd>窗口内是否有乳酸结果</dd>
            <dt>抗菌药物</dt><dd>窗口内是否有给药执行</dd>
            <dt>血培养</dt><dd>窗口内是否送检血培养</dd>
            <dt>先培养后抗菌</dt><dd>培养时间早于首剂抗菌药</dd>
            <dt>液体复苏</dt><dd>触发时需补液达标</dd>
          </div>
        </div>
      </section>
    </div>

    <!-- ═══ 数据来源 ═══ -->
    <div *ngIf="tab === 'source'" class="grid-2">
      <section class="card">
        <h2>检验数据来源</h2>
        <p class="hint">每条记录可回溯到具体表与记录号</p>
        <div *ngFor="let l of labs | slice:0:8" style="padding:10px 0; border-bottom:1px solid var(--color-border)">
          <div class="small">
            <strong>{{ labName(l.itemCode, l.itemName) }}</strong>
            · {{ l.result }} {{ l.unit }}
            <span class="muted"> · {{ l.eventTime | date: 'MM-dd HH:mm' }}</span>
          </div>
          <div class="muted small" style="font-family:monospace; margin-top:2px">
            {{ collLabel(l.sourceCollection) }} · 记录号 {{ l.sourceId }}
          </div>
        </div>
        <p class="empty" *ngIf="!labs.length">无检验数据</p>
      </section>
      <section class="card">
        <h2>用药数据来源</h2>
        <p class="hint">来自执行用药记录</p>
        <div *ngFor="let a of abxList | slice:0:8" style="padding:10px 0; border-bottom:1px solid var(--color-border)">
          <div class="small">
            <strong>{{ drugLabel(a.drugName) }}</strong>
            <span class="muted"> · {{ a.startTime | date: 'MM-dd HH:mm' }}</span>
          </div>
          <div class="muted small" style="font-family:monospace; margin-top:2px">
            {{ collLabel(a.sourceCollection) }} · 记录号 {{ a.sourceId }}
          </div>
        </div>
        <p class="empty" *ngIf="!abxList.length">无用药数据</p>
      </section>
    </div>
  `,
})
export class PatientDetailPage implements OnInit {
  @ViewChild('chartCanvas') chartCanvas!: ElementRef<HTMLCanvasElement>;

  patientId = '';
  patient?: CohortPatient;
  episode?: SepsisEpisode;
  outcome?: OutcomeRecord;
  labs: LabPoint[] = [];
  abxList: AbxRecord[] = [];
  bundles: BundleRecord[] = [];
  tab = 'overview';
  labFilter = '';
  error = '';
  labsError = '';
  abxError = '';

  windows = [
    { key: '1h', label: '1 小时窗口' },
    { key: '3h', label: '3 小时窗口' },
    { key: '6h', label: '6 小时窗口' },
  ];

  constructor(private route: ActivatedRoute, private api: ApiService) {}

  get labCodes(): string[] {
    return [...new Set(this.labs.map(l => l.itemCode || l.itemName || '').filter(Boolean))].sort();
  }

  get filteredLabs(): LabPoint[] {
    let list = this.labs;
    if (this.labFilter) {
      list = list.filter(l => (l.itemCode || l.itemName) === this.labFilter);
    }
    return list;
  }

  /** Chart series: only one itemCode at a time; "all" picks the item with most points. */
  get chartLabs(): LabPoint[] {
    if (this.labFilter) return this.filteredLabs;
    const counts = new Map<string, number>();
    for (const l of this.labs) {
      if (l.value == null) continue;
      const k = l.itemCode || l.itemName || '';
      counts.set(k, (counts.get(k) || 0) + 1);
    }
    let best = '';
    let bestN = -1;
    for (const [k, n] of counts) if (n > bestN) { bestN = n; best = k; }
    if (!best) return [];
    return this.labs.filter(l => (l.itemCode || l.itemName || '') === best && l.value != null);
  }

  get icdCodes(): string[] {
    return this.patient?.sepsisIcdCodes || [];
  }

  get admissionDx(): string[] {
    const d = this.patient?.demographics as { admissionDiagnosis?: string } | undefined;
    return splitList(d?.admissionDiagnosis);
  }

  get specialCount(): number {
    return this.abxList.filter(a => a.grade === 'special').length;
  }

  get dictCount(): number {
    return this.abxList.filter(a => a.matchMethod === 'dictionary').length;
  }

  get kwCount(): number {
    return this.abxList.filter(a => a.matchMethod === 'keyword').length;
  }

  ngOnInit(): void {
    this.patientId = this.route.snapshot.paramMap.get('id') || '';
    if (!this.patientId) {
      this.error = '缺少患者标识';
      return;
    }
    this.loadAll();
  }

  switchTab(t: string): void {
    this.tab = t;
    if (t === 'labs') {
      setTimeout(() => this.drawChart(), 0);
    }
  }

  back(): void {
    window.location.href = '/roster';
  }

  bundleFor(w: string): BundleRecord | undefined {
    return this.bundles.find(b => b.window === w);
  }

  itemKeys(b: BundleRecord): string[] {
    return b.items ? Object.keys(b.items) : [];
  }

  // ---- 标签方法 ----

  statusLabel(s?: string): string {
    return patientStatus(s);
  }

  sourceLabel(s?: string): string {
    return cohortSource(s);
  }

  confirmLabel(s?: string): string {
    return confirmStatus(s);
  }

  stateLabel(s?: string): string {
    return bundleState(s);
  }

  methodLabel(s?: string): string {
    return matchMethod(s);
  }

  collLabel(c?: string): string {
    return collLabel(c);
  }

  labName(code?: string | null, name?: string | null): string {
    return labLabel(code, name);
  }

  drugLabel(name?: string): string {
    return cleanDrugName(name) || '—';
  }

  fmtH(h?: number | null): string {
    return fmtHours(h);
  }

  execLabel(s?: string): string {
    switch (s) {
      case 'finished': return '已完成';
      case 'running': return '执行中';
      case 'stopped': return '已停止';
      case 'paused': return '已暂停';
      default: return s || '—';
    }
  }

  itemLabel(key: string, fallback?: string): string {
    const map: Record<string, string> = {
      A1: '乳酸测定', A2: '复测乳酸',
      B1: '抗菌药物执行', B2: '血培养送检', B3: '先培养后抗菌',
      C1: '血压触发', C2: '乳酸触发', C3: '液体复苏',
    };
    return map[key] || fallback || key;
  }

  failLabel(r: string): string {
    const map: Record<string, string> = {
      AB_MISSING: '未见抗菌药执行',
      BC_MISSING: '未见血培养',
      BC_AFTER_AB: '抗菌药早于血培养',
      DATA_MISSING: '数据缺失',
      DATA_MISSING_LAC: '未取到乳酸',
      FLUID_MISSING: '未见补液执行',
      WINDOW_OPEN: '窗口未结束',
    };
    return map[r] || r;
  }

  private loadAll(): void {
    this.api.patientSummary(this.patientId).subscribe({
      next: data => {
        this.patient = data['patient'] as CohortPatient;
        this.episode = ((data['episodes'] as SepsisEpisode[]) || [])[0];
        this.outcome = ((data['outcomes'] as OutcomeRecord[]) || [])[0];
        this.bundles = (data['bundles'] as BundleRecord[]) || [];
        this.error = '';
      },
      error: e => (this.error = '加载患者失败：' + (e?.error?.message || e?.message || e)),
    });
    this.api.labs(this.patientId).subscribe({
      next: l => {
        this.labs = l || [];
        this.labsError = '';
        if (this.tab === 'labs') this.drawChart();
      },
      error: e => {
        this.labs = [];
        this.labsError = '检验加载失败：' + (e?.error?.message || e?.message || e);
      },
    });
    this.api.abx(this.patientId).subscribe({
      next: a => {
        this.abxList = a || [];
        this.abxError = '';
      },
      error: e => {
        this.abxList = [];
        this.abxError = '抗菌药加载失败：' + (e?.error?.message || e?.message || e);
      },
    });
    this.api.bundles(this.patientId).subscribe({
      next: b => (this.bundles = b || []),
      error: () => undefined,
    });
  }

  drawChart(): void {
    const canvas = this.chartCanvas?.nativeElement;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const w = canvas.width;
    const h = canvas.height;
    ctx.clearRect(0, 0, w, h);

    const points = this.chartLabs
      .filter(l => l.value != null && l.eventTime)
      .map(l => ({
        t: new Date(l.eventTime!).getTime(),
        v: l.value as number,
        name: labLabel(l.itemCode, l.itemName),
      }))
      .sort((a, b) => a.t - b.t);

    if (points.length < 1) {
      ctx.fillStyle = '#9CA3AF';
      ctx.font = '13px sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('没有可绘制的数值型检验结果', w / 2, h / 2);
      return;
    }

    const pad = { l: 52, r: 16, t: 20, b: 30 };
    const xs = points.map(p => p.t);
    const ys = points.map(p => p.v);
    const minX = Math.min(...xs);
    const maxX = Math.max(...xs);
    let minY = Math.min(...ys);
    let maxY = Math.max(...ys);
    if (minY === maxY) {
      minY -= 1;
      maxY += 1;
    }
    const spanX = maxX - minX || 1;
    const spanY = maxY - minY || 1;

    const sx = (t: number) => pad.l + ((t - minX) / spanX) * (w - pad.l - pad.r);
    const sy = (v: number) => h - pad.b - ((v - minY) / spanY) * (h - pad.t - pad.b);

    // 坐标轴
    ctx.strokeStyle = '#E5E7EB';
    ctx.fillStyle = '#9CA3AF';
    ctx.font = '11px sans-serif';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(pad.l, pad.t);
    ctx.lineTo(pad.l, h - pad.b);
    ctx.lineTo(w - pad.r, h - pad.b);
    ctx.stroke();

    // Y 轴刻度
    ctx.textAlign = 'right';
    for (let i = 0; i <= 4; i++) {
      const v = minY + (spanY * i) / 4;
      const y = sy(v);
      ctx.fillText(v.toFixed(1), pad.l - 6, y + 3);
      ctx.strokeStyle = '#F0F2F5';
      ctx.beginPath();
      ctx.moveTo(pad.l, y);
      ctx.lineTo(w - pad.r, y);
      ctx.stroke();
    }

    // X 轴时间
    ctx.textAlign = 'center';
    ctx.fillStyle = '#9CA3AF';
    const fmtT = (t: number) => {
      const d = new Date(t);
      const p2 = (n: number) => String(n).padStart(2, '0');
      return `${p2(d.getMonth() + 1)}-${p2(d.getDate())} ${p2(d.getHours())}:${p2(d.getMinutes())}`;
    };
    ctx.fillText(fmtT(minX), sx(minX), h - 8);
    ctx.fillText(fmtT((minX + maxX) / 2), sx((minX + maxX) / 2), h - 8);
    ctx.fillText(fmtT(maxX), sx(maxX), h - 8);

    // 折线
    ctx.strokeStyle = '#2563EB';
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    points.forEach((p, i) => {
      const x = sx(p.t);
      const y = sy(p.v);
      if (i === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    });
    ctx.stroke();

    // 数据点
    ctx.fillStyle = '#2563EB';
    points.forEach(p => {
      ctx.beginPath();
      ctx.arc(sx(p.t), sy(p.v), 3, 0, Math.PI * 2);
      ctx.fill();
    });

    // 标题
    ctx.fillStyle = '#111827';
    ctx.font = 'bold 12px sans-serif';
    ctx.textAlign = 'left';
    const label = this.labFilter ? labLabel(this.labFilter) : (points[0]?.name ?? '检验');
    ctx.fillText(`${label}（${points.length} 个数据点）`, pad.l, 13);
  }
}
