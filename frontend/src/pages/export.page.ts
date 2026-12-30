import { Component, OnDestroy, OnInit } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { NgIf, NgFor } from '@angular/common';
import { FormsModule } from '@angular/forms';

interface ExportField {
  key: string;
  label: string;
}

interface ExportTemplate {
  key: string;
  name: string;
  desc: string;
  fields: ExportField[];
  selected: boolean;
}

@Component({
  selector: 'app-export',
  standalone: true,
  imports: [FormsModule, NgIf, NgFor],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">导出</p>
        <h1>{{ tab === 'quick' ? '快捷导出' : '模板导出' }}</h1>
      </div>
    </div>

    <div class="tabs">
      <button class="tab" [class.active]="tab === 'quick'" (click)="setTab('quick')">快捷导出</button>
      <button class="tab" [class.active]="tab === 'template'" (click)="setTab('template')">模板导出</button>
    </div>

    <!-- ═══ 快捷导出 ═══ -->
    <div *ngIf="tab === 'quick'">
      <section class="card" style="margin-bottom:14px; border-color: var(--color-primary)">
        <div style="display:flex; justify-content:space-between; align-items:center; gap:16px; flex-wrap:wrap">
          <div>
            <h2>MIMIC-III 风格科研数据包 <span class="tag info" style="margin-left:6px">患者_id原样关联</span></h2>
            <p class="hint" *ngIf="mimicStatus">
              存储桶：{{ mimicStatus.bucket }} · ZIP
              <span class="tag" [class.normal]="mimicStatus.zipFresh" [class.warning]="!mimicStatus.zipFresh">
                {{ mimicStatus.zipFresh ? '已就绪，点击即下' : '待生成' }}
              </span>
              <span *ngIf="mimicStatus.zipBuilding" class="tag warning">生成中…（后台写入存储桶）</span>
              <span *ngIf="zipNote" class="tag muted" style="margin-left:6px">{{ zipNote }}</span>
            </p>
            <p class="hint" *ngIf="!mimicStatus">初始化存储桶状态…</p>
            <div class="pill-row" style="margin-top:8px" *ngIf="mimicPreview">
              <span class="tag muted" *ngFor="let t of mimicRows">
                {{ t.name }} <strong class="num">{{ t.n }}</strong>
              </span>
            </div>
            <p class="error" *ngIf="mimicError">{{ mimicError }}</p>
          </div>
          <div style="display:flex; gap:8px; flex-shrink:0; align-items:flex-start">
            <button (click)="loadMimicPreview()" [disabled]="mimicLoading">
              {{ mimicLoading ? '统计中…' : '预览表结构' }}
            </button>
            <button (click)="rebuildZip()" [disabled]="zipBusy" title="忽略桶内文件，强制重建 ZIP 并写入存储桶">
              {{ zipBusy ? '重建中…' : '强制重建 ZIP' }}
            </button>
            <button class="primary" (click)="downloadZip()" [disabled]="zipBusy || (mimicStatus?.zipBuilding === true && !mimicStatus?.zipFresh)">
              {{ zipBusy || (mimicStatus?.zipBuilding === true && !mimicStatus?.zipFresh) ? '写入存储桶中…' : '下载 ZIP（自动取桶）' }}
            </button>
          </div>
        </div>
      </section>

      <section class="card" style="margin-bottom:14px">
        <div style="display:flex; justify-content:space-between; align-items:center; gap:16px; flex-wrap:wrap">
          <div>
            <h2>科研变量覆盖率报告</h2>
            <p class="hint">实时统计队列内生命体征、评分、检验和用药的记录量及患者覆盖率；CSV 含 UTF-8 BOM，可直接用 Excel 打开。</p>
          </div>
          <a class="btn primary" href="/api/export/coverage.csv" style="text-decoration:none">下载覆盖率 CSV</a>
        </div>
      </section>

      <section class="card" style="margin-bottom:14px">
        <div style="display:flex; justify-content:space-between; align-items:center; gap:16px; flex-wrap:wrap">
          <div>
            <h2>轨迹预测先导结果</h2>
            <p class="hint">生命体征轨迹 / SOFA 重建 / 多时点指标 / 调整死亡等聚合导出；需先在「轨迹预测」运行过分析。</p>
          </div>
          <div style="display:flex; gap:8px; flex-shrink:0">
            <a class="btn" href="/trajectory-pilot" style="text-decoration:none">去运行分析</a>
            <a class="btn primary" href="/api/phenotypes/trajectory-pilot/export.csv" style="text-decoration:none">下载轨迹 CSV</a>
          </div>
        </div>
      </section>

      <section class="card">
        <div style="display:flex; justify-content:space-between; align-items:center; gap:16px; flex-wrap:wrap">
          <div>
            <h2>动态分型结果</h2>
            <p class="hint">K-means 在线分型聚合摘要（不含患者级 features；完整 CSV 在分型页下载）。</p>
          </div>
          <div style="display:flex; gap:8px; flex-shrink:0">
            <a class="btn" href="/phenotypes" style="text-decoration:none">打开分型页</a>
            <a class="btn primary" href="/api/export/phenotype-summary.csv" style="text-decoration:none">下载分型摘要 CSV</a>
          </div>
        </div>
      </section>
    </div>

    <!-- ═══ 模板导出 ═══ -->
    <div *ngIf="tab === 'template'" class="grid-2">
      <section class="card">
        <h2>导出模板</h2>
        <p class="hint">每个模板对应一类科研用途</p>
        <div *ngFor="let t of templates" class="card"
             style="margin-bottom:10px; padding:12px 14px; cursor:pointer"
             [style.border-color]="t.selected ? 'var(--color-primary)' : 'var(--color-border)'"
             [style.background]="t.selected ? 'var(--color-primary-bg)' : 'var(--color-bg-surface)'"
             (click)="select(t)">
          <label style="display:flex; gap:10px; align-items:flex-start; cursor:pointer">
            <input type="radio" name="tpl" [checked]="t.selected" (click)="$event.stopPropagation(); select(t)" />
            <span>
              <strong>{{ t.name }}</strong>
              <span class="muted small" style="display:block">{{ t.desc }}</span>
              <span class="pill-row" style="margin-top:6px">
                <span class="tag muted" *ngFor="let f of t.fields.slice(0, 6)">{{ f.label }}</span>
                <span class="tag muted" *ngIf="t.fields.length > 6">+{{ t.fields.length - 6 }}</span>
              </span>
            </span>
          </label>
        </div>
      </section>

      <section class="card">
        <h2>导出选项</h2>
        <p class="hint">生成前确认</p>
        <div class="kv" style="margin-top:10px">
          <dt>去标识化</dt>
          <dd>
            <label style="display:flex; gap:6px; align-items:center; cursor:pointer">
              <input type="checkbox" [(ngModel)]="deidentify" />
              脱敏姓名与住院号
            </label>
          </dd>
          <dt>文件格式</dt>
          <dd>
            <select [(ngModel)]="format">
              <option value="csv">CSV（Excel / R 可直接打开）</option>
              <option value="json">JSON（程序处理）</option>
            </select>
          </dd>
          <dt>包含列数</dt>
          <dd>{{ current?.fields?.length || 0 }} 列</dd>
          <dt>列名语言</dt>
          <dd>中文表头</dd>
        </div>

        <div style="margin-top:18px; display:flex; gap:8px">
          <button class="primary" (click)="generate()" [disabled]="!current || generating">
            {{ generating ? '生成中…' : '生成导出文件' }}
          </button>
          <button (click)="download()" [disabled]="!blobUrl">下载</button>
        </div>

        <p class="error" *ngIf="error">{{ error }}</p>
        <p class="muted small" *ngIf="message" style="margin-top:10px">{{ message }}</p>

        <div style="margin-top:20px; border-top:1px solid var(--color-border); padding-top:14px">
          <h2 style="font-size:13px">本次会话导出记录</h2>
          <div class="kv" style="margin-top:8px" *ngFor="let h of history">
            <dt>{{ h.time }}</dt>
            <dd>{{ h.name }} · {{ h.rows >= 0 ? (h.rows + ' 行') : '后端导出' }} · {{ h.format }}</dd>
          </div>
          <p class="muted small" *ngIf="!history.length">尚无导出记录</p>
        </div>
      </section>
    </div>
  `,
})
export class ExportPage implements OnInit, OnDestroy {
  tab: 'quick' | 'template' = 'quick';
  private statusTimer: ReturnType<typeof setInterval> | null = null;
  zipBusy = false;
  zipNote = '';
  templates: ExportTemplate[] = [
    {
      key: 'baseline',
      name: '队列基线特征表（Table 1）',
      desc: '人口学、入组依据、住院时长、休克标志 — 论文基线表常用',
      fields: [
        { key: 'patientId', label: '患者标识' },
        { key: 'name', label: '姓名' },
        { key: 'gender', label: '性别' },
        { key: 'bed', label: '床号' },
        { key: 'dept', label: '科室' },
        { key: 'icuAdmissionTime', label: '入科时间' },
        { key: 'icuDischargeTime', label: '出科时间' },
        { key: 'cohortSource', label: '入组依据' },
        { key: 'sepsisIcdCodes', label: '脓毒症ICD编码' },
        { key: 'status', label: '患者状态' },
      ],
      selected: true,
    },
    {
      key: 'bundle',
      name: '集束化治疗专病宽表',
      desc: '识别时点、评分、抗菌药首剂、休克标志 — 质控与疗效分析',
      fields: [
        { key: 'patientId', label: '患者标识' },
        { key: 'name', label: '姓名' },
        { key: 'icuAdmissionTime', label: '入科时间' },
        { key: 'cohortSource', label: '入组依据' },
        { key: 'sepsisIcdCodes', label: 'ICD编码' },
        { key: 'status', label: '患者状态' },
        { key: 'gender', label: '性别' },
        { key: 'bed', label: '床号' },
        { key: 'dept', label: '科室' },
        { key: 'mrn', label: '住院号' },
      ],
      selected: false,
    },
    {
      key: 'labs',
      name: '检验时序长表',
      desc: '每行一条检验结果，含来源记录号 — 适合 Python / R 作图',
      // 与 /api/export/labs.csv 表头一致
      fields: [
        { key: 'patient_id', label: '患者标识' },
        { key: 'hisPid', label: '院内患者号' },
        { key: 'itemCode', label: '检验项目编码' },
        { key: 'itemName', label: '检验项目名称' },
        { key: 'result', label: '结果' },
        { key: 'value', label: '数值' },
        { key: 'unit', label: '单位' },
        { key: 'flag', label: '异常标志' },
        { key: 'eventTime', label: '采样/审核时间' },
        { key: 'sourceCollection', label: '数据来源表' },
        { key: 'sourceId', label: '来源记录号' },
      ],
      selected: false,
    },
    {
      key: 'abx',
      name: '抗菌药物明细',
      desc: '每次给药记录、分级、识别方式、相对识别时点 — 用药合理性分析',
      // 与 /api/export/abx.csv 表头一致
      fields: [
        { key: 'patient_id', label: '患者标识' },
        { key: 'drugCode', label: '药品编码' },
        { key: 'drugName', label: '药品名称' },
        { key: 'dose', label: '剂量' },
        { key: 'unit', label: '单位' },
        { key: 'startTime', label: '给药时间' },
        { key: 'endTime', label: '结束时间' },
        { key: 'status', label: '执行状态' },
        { key: 'grade', label: '使用级' },
        { key: 'matchMethod', label: '识别方式' },
        { key: 'hoursFromT0', label: '相对T0小时数' },
      ],
      selected: false,
    },
  ];

  deidentify = true;
  format = 'csv';
  generating = false;
  blobUrl = '';
  error = '';
  message = '';
  history: { time: string; name: string; rows: number; format: string }[] = [];

  // MIMIC 导出
  mimicPreview: Record<string, number> | null = null;
  mimicLoading = false;
  mimicError = '';
  mimicStatus: { bucket?: string; zipFresh?: boolean; zipBuilding?: boolean; files?: unknown[] } | null = null;

  constructor(private route: ActivatedRoute) {}

  ngOnInit(): void {
    this.route.url.subscribe(segments => {
      const path = segments.map(s => s.path).join('/');
      if (path.includes('template')) this.tab = 'template';
      else if (path.includes('quick')) this.tab = 'quick';
      else this.tab = 'quick';
    });
    this.route.queryParamMap.subscribe(qp => {
      const t = qp.get('tab');
      if (t === 'template' || t === 'quick') this.tab = t;
    });
    this.loadMimicStatus();
    this.resetIdleStatusTimer();
  }

  ngOnDestroy(): void {
    if (this.statusTimer) clearInterval(this.statusTimer);
  }

  loadMimicStatus(silent = false): Promise<void> {
    return fetch('/api/export/mimic/status')
      .then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
      .then((d: { bucket?: string; zipFresh?: boolean; zipBuilding?: boolean; files?: unknown[] }) => {
        const wasBuilding = this.mimicStatus?.zipBuilding;
        this.mimicStatus = d;
        if (!silent) {
          if (d.zipFresh) this.zipNote = '桶内 ZIP 新鲜，点击直接下载';
          else if (d.zipBuilding) this.zipNote = '后台生成中，完成后自动可下';
          else this.zipNote = '桶内暂无新鲜 ZIP，点击时自动生成并写入';
        }
        if (wasBuilding && d.zipFresh && !d.zipBuilding && !this.zipBusy) {
          this.zipNote = 'ZIP 已写入存储桶';
        }
      })
      .catch(() => { /* ignore */ });
  }

  /** 点击下载：桶内有则秒下；无则后端生成并写入后再下 */
  downloadZip(): void {
    this.triggerZip('/api/export/mimic/zip', false);
  }

  /** 强制重建：后端重建 ZIP 并覆盖写入存储桶 */
  rebuildZip(): void {
    this.triggerZip('/api/export/mimic/zip?generate=true', true);
  }

  private triggerZip(url: string, force: boolean): void {
    if (this.zipBusy) return;
    if (this.mimicStatus?.zipBuilding && !this.mimicStatus?.zipFresh) {
      this.zipNote = force ? '已有生成任务，请等完成后再重建' : '仍在写入存储桶，请稍候再点';
      void this.loadMimicStatus(true);
      return;
    }
    this.zipBusy = true;
    this.zipNote = force ? '强制重建并写入存储桶…' : '检查存储桶并下载…';
    this.mimicError = '';
    // force：先清「已就绪」，避免轮询用旧 zipFresh 误判完成
    if (force && this.mimicStatus) {
      this.mimicStatus = { ...this.mimicStatus, zipFresh: false };
    }

    if (force) {
      // fetch：可区分 503/错误，避免把「正在生成」文本存成 zip
      fetch(url)
        .then(async r => {
          if (r.status === 503) {
            this.zipBusy = false;
            this.zipNote = '后端仍在生成，请稍候再重建';
            this.resetIdleStatusTimer();
            void this.loadMimicStatus(true);
            return;
          }
          if (!r.ok) throw new Error('HTTP ' + r.status);
          const blob = await r.blob();
          const objectUrl = URL.createObjectURL(blob);
          const a = document.createElement('a');
          a.href = objectUrl;
          a.download = 'sepsis_mimic3_rebuild.zip';
          a.click();
          setTimeout(() => URL.revokeObjectURL(objectUrl), 10_000);
          this.zipBusy = false;
          this.zipNote = '重建完成，已写入存储桶并开始下载';
          this.resetIdleStatusTimer();
          void this.loadMimicStatus(true);
        })
        .catch(e => {
          this.zipBusy = false;
          this.zipNote = '重建失败：' + (e?.message || e);
          this.resetIdleStatusTimer();
        });
      // 同步轮询：fetch 未返回前 building 应为 true
      this.startZipPolling(true, true);
      return;
    }

    // 普通下载：浏览器直接跟 Content-Disposition，桶内命中秒下
    const a = document.createElement('a');
    a.href = url;
    a.download = '';
    a.click();
    this.startZipPolling(false, false);
  }

  private startZipPolling(force: boolean, expectNetworkWait: boolean): void {
    if (this.statusTimer) clearInterval(this.statusTimer);
    let ticks = 0;
    let sawBuilding = false;
    this.statusTimer = setInterval(() => {
      ticks++;
      void this.loadMimicStatus(true).then(() => {
        // fetch 路径在 then 里已解锁则停表
        if (!this.zipBusy) {
          if (this.statusTimer) {
            clearInterval(this.statusTimer);
            this.statusTimer = null;
          }
          return;
        }
        const fresh = !!this.mimicStatus?.zipFresh;
        const building = !!this.mimicStatus?.zipBuilding;
        if (building) sawBuilding = true;

        if (expectNetworkWait) {
          // force fetch：以 HTTP 完成为准；轮询只更新提示
          if (building) this.zipNote = 'ZIP 生成中，写入存储桶后自动可下…';
          if (ticks >= 36) {
            this.zipBusy = false;
            this.zipNote = '重建超时，请稍后点状态确认';
            this.resetIdleStatusTimer();
          }
          return;
        }

        const done = fresh && !building;
        if (done) {
          this.zipBusy = false;
          this.zipNote = '已从存储桶就绪/下载完成';
          this.resetIdleStatusTimer();
          return;
        }
        if (building) {
          this.zipNote = 'ZIP 生成中，写入存储桶后自动可下…';
        }
        if (ticks >= 36) {
          this.zipBusy = false;
          this.zipNote = '仍在处理；可稍后再点下载';
          this.resetIdleStatusTimer();
        }
      });
    }, 5_000);
  }

  private resetIdleStatusTimer(): void {
    if (this.statusTimer) clearInterval(this.statusTimer);
    this.statusTimer = setInterval(() => {
      if (this.tab === 'quick' && !this.zipBusy) this.loadMimicStatus(true);
    }, 20_000);
  }

  setTab(t: 'quick' | 'template'): void {
    this.tab = t;
    // keep URL in sync for sidebar active state
    const url = t === 'template' ? '/export/template' : '/export/quick';
    if (window.location.pathname !== url) {
      window.history.replaceState(null, '', url);
    }
  }

  get mimicRows(): { name: string; n: number }[] {
    if (!this.mimicPreview) return [];
    const label: Record<string, string> = {
      'patients.csv': '患者',
      'admissions.csv': '住院',
      'icustays.csv': 'ICU入住',
      'diagnoses_icd.csv': '诊断',
      'labevents.csv': '检验',
      'prescriptions.csv': '用药',
      'vasopressors.csv': '升压药执行',
      'fluid_executions.csv': '液体执行',
      'd_icd_diagnoses.csv': '字典',
      'README.txt': '说明',
    };
    return Object.entries(this.mimicPreview).map(([k, n]) => ({
      name: label[k] || k,
      n,
    }));
  }

  loadMimicPreview(): void {
    this.mimicLoading = true;
    this.mimicError = '';
    fetch('/api/export/mimic/preview')
      .then(r => {
        if (!r.ok) throw new Error('HTTP ' + r.status);
        return r.json();
      })
      .then((d: { tables?: Record<string, number> }) => {
        this.mimicPreview = d.tables || {};
        this.mimicLoading = false;
      })
      .catch(e => {
        this.mimicLoading = false;
        this.mimicError = '预览失败：' + (e?.message || e);
      });
  }

  get current(): ExportTemplate | undefined {
    return this.templates.find(t => t.selected);
  }

  select(t: ExportTemplate): void {
    this.templates.forEach(x => (x.selected = x === t));
    if (this.blobUrl) URL.revokeObjectURL(this.blobUrl);
    this.blobUrl = '';
    this.message = '';
  }

  generate(): void {
    const tpl = this.current;
    if (!tpl) return;
    this.generating = true;
    this.error = '';
    this.message = '';

    // Route by template key: cohort vs labs vs abx
    const key = tpl.key;
    const isLabLike = key === 'labs' || key === 'lab' || key === 'abx' || key === 'antibiotics';
    let url = '/api/cohort?size=10000&page=0';
    if (key === 'labs' || key === 'lab') url = '/api/export/labs.csv';
    else if (key === 'abx' || key === 'antibiotics') url = '/api/export/abx.csv';

    // labs/abx: always fetch backend CSV (authoritative). If user chose JSON format, convert CSV→JSON client-side.
    if (isLabLike) {
      fetch(url)
        .then(r => {
          if (!r.ok) throw new Error('HTTP ' + r.status);
          return r.text();
        })
        .then(text => {
          let content: string;
          let mime: string;
          let fmtLabel: string;
          let rowCount = -1;
          if (this.format === 'json') {
            const parsed = this.csvToJson(text);
            content = JSON.stringify(parsed.rows, null, 2);
            mime = 'application/json';
            fmtLabel = 'JSON';
            rowCount = parsed.rows.length;
          } else {
            content = text;
            mime = 'text/csv;charset=utf-8';
            fmtLabel = 'CSV';
            // count data lines minus header
            const lines = text.replace(/\n$/, '').split('\n');
            rowCount = Math.max(0, lines.length - 1);
          }
          const blob = new Blob([content], { type: mime });
          if (this.blobUrl) URL.revokeObjectURL(this.blobUrl);
          this.blobUrl = URL.createObjectURL(blob);
          this.generating = false;
          this.message = `已生成 ${tpl.name}（${fmtLabel}${rowCount >= 0 ? ' · ' + rowCount + ' 行' : ''}）`;
          this.history.unshift({
            time: new Date().toLocaleTimeString('zh-CN'),
            name: tpl.name,
            rows: rowCount,
            format: fmtLabel,
          });
        })
        .catch(e => {
          this.generating = false;
          this.error = '生成失败：' + (e?.message || e);
        });
      return;
    }

    fetch(url)
      .then(r => {
        if (!r.ok) throw new Error('HTTP ' + r.status);
        return r.json();
      })
      .then((data: { items?: Record<string, unknown>[] }) => {
        const items = data.items || [];
        const cols = tpl.fields;
        const rows = items.map(orig => {
          const row: Record<string, unknown> = {};
          for (const f of cols) {
            let v = orig[f.key];
            if (f.key === 'cohortSource') v = this.sourceLabel(String(v ?? ''));
            if (f.key === 'status') v = this.statusLabel(String(v ?? ''));
            if (f.key === 'sepsisIcdCodes') v = Array.isArray(v) ? v.join(' ') : String(v ?? '');
            if (this.deidentify && f.key === 'name') v = this.mask(String(v ?? ''));
            if (this.deidentify && f.key === 'mrn') v = this.mask(String(v ?? ''));
            row[f.label] = Array.isArray(v) ? v.join('|') : (v ?? '');
          }
          return row;
        });

        const headers = cols.map(c => c.label);
        const content = this.format === 'csv'
          ? this.toCsv(rows, headers)
          : JSON.stringify(rows, null, 2);
        const blob = new Blob([content], {
          type: this.format === 'csv' ? 'text/csv;charset=utf-8' : 'application/json',
        });
        if (this.blobUrl) URL.revokeObjectURL(this.blobUrl);
        this.blobUrl = URL.createObjectURL(blob);
        this.generating = false;
        this.message = `已生成 ${rows.length} 行 × ${cols.length} 列 · ${tpl.name}`;
        this.history.unshift({
          time: new Date().toLocaleTimeString('zh-CN'),
          name: tpl.name,
          rows: rows.length,
          format: this.format === 'csv' ? 'CSV' : 'JSON',
        });
      })
      .catch(e => {
        this.generating = false;
        this.error = '生成失败：' + (e?.message || e);
      });
  }

  /** Minimal CSV→JSON for labs/abx backend CSV (first row = header). */
  private csvToJson(text: string): { rows: Record<string, string>[] } {
    const lines = text.replace(/^﻿/, '').replace(/\n$/, '').split('\n');
    if (!lines.length) return { rows: [] };
    const headers = this.splitCsvLine(lines[0]);
    const rows: Record<string, string>[] = [];
    for (let i = 1; i < lines.length; i++) {
      if (!lines[i]) continue;
      const cells = this.splitCsvLine(lines[i]);
      const row: Record<string, string> = {};
      headers.forEach((h, idx) => { row[h] = cells[idx] ?? ''; });
      rows.push(row);
    }
    return { rows };
  }

  private splitCsvLine(line: string): string[] {
    const out: string[] = [];
    let cur = '';
    let quoted = false;
    for (let i = 0; i < line.length; i++) {
      const c = line[i];
      if (quoted) {
        if (c === '"' && line[i + 1] === '"') { cur += '"'; i++; }
        else if (c === '"') quoted = false;
        else cur += c;
      } else if (c === '"') quoted = true;
      else if (c === ',') { out.push(cur); cur = ''; }
      else cur += c;
    }
    out.push(cur);
    return out;
  }

  download(): void {
    if (!this.blobUrl) return;
    const a = document.createElement('a');
    a.href = this.blobUrl;
    const names: Record<string, string> = {
      baseline: '队列基线特征表',
      bundle: '集束化专病宽表',
      labs: '检验时序长表',
      abx: '抗菌药物明细',
    };
    a.download = `脓毒症专病库_${names[this.current?.key || ''] || '导出'}.${this.format}`;
    a.click();
  }

  private sourceLabel(s: string): string {
    return s === 'icd' ? 'ICD编码' : s === 'diagnosis_label' ? '诊断标签' : s || '';
  }

  private statusLabel(s: string): string {
    // 与 roster/overview 同一映射，覆盖 admitted / wait_discharged 等
    const map: Record<string, string> = {
      invalid: '在科',
      active: '在科',
      admitted: '在科',
      wait_discharged: '待出科',
      discharged: '已出科',
      pending_review: '待复核',
      confirmed: '已确认',
      suspected: '疑似',
    };
    return map[s] || s || '';
  }

  private mask(s: string): string {
    if (!s) return '';
    if (s.length <= 2) return '*'.repeat(s.length);
    return s[0] + '*'.repeat(s.length - 2) + s[s.length - 1];
  }

  private toCsv(rows: Record<string, unknown>[], cols: string[]): string {
    const esc = (v: unknown) => {
      const s = String(v ?? '');
      return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
    };
    const head = cols.map(c => esc(c)).join(',');
    const body = rows.map(r => cols.map(c => esc(r[c])).join(','));
    return '﻿' + [head, ...body].join('\n');
  }
}
