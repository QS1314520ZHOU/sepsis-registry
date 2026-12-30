import { Component, OnDestroy, OnInit } from '@angular/core';
import { ApiService, CohortPatient } from '../shared/api.service';
import { DatePipe, NgIf, NgFor } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { cohortSource, patientStatus, shortList, splitList } from '../shared/format';

@Component({
  selector: 'app-roster',
  standalone: true,
  imports: [DatePipe, FormsModule, NgIf, NgFor],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">队列</p>
        <h1>患者名册</h1>
        <p class="sub">共 {{ total }} 人 · 点击任意行查看检验、用药与结局详情</p>
      </div>
    </div>

    <div class="filterbar">
      <input type="search" placeholder="搜索姓名 / 住院号 / 床号"
             [(ngModel)]="keyword" (keyup.enter)="search()" />
      <select [(ngModel)]="source" (change)="search()">
        <option value="">全部入组依据</option>
        <option value="icd">ICD 编码</option>
        <option value="diagnosis_label">诊断标签</option>
      </select>
      <button (click)="search()">查询</button>
      <button (click)="clear()">重置</button>
    </div>
    <div class="filterbar">
      <strong>科室</strong>
      <span class="muted" *ngIf="currentDept">当前科室：{{ currentDept }}</span>
      <span class="muted" *ngIf="!currentDept">未收到宿主科室信息</span>
      <button (click)="selectAllDepartments()">全选科室</button>
      <button (click)="selectCurrentDepartment()" [disabled]="!currentDept">当前科室</button>
      <label *ngFor="let dept of departments" class="dept-option">
        <input type="checkbox" [checked]="allDepartmentsSelected || selectedDepartments.includes(dept)" (change)="toggleDepartment(dept, $event)" />
        {{ dept }}
      </label>
    </div>

    <p class="error" *ngIf="error">{{ error }}</p>

    <section class="card" style="padding:0">
      <div class="tablewrap">
        <table>
          <thead>
            <tr>
              <th>床号</th>
              <th>姓名</th>
              <th>性别</th>
              <th>住院号</th>
              <th>入科时间</th>
              <th>出科时间</th>
              <th>入组依据</th>
              <th>脓毒症相关诊断</th>
              <th>入院主要诊断</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr *ngFor="let p of items" class="rowlink" (click)="go(p)">
              <td>{{ p.bed || '—' }}</td>
              <td><strong>{{ p.name || '—' }}</strong></td>
              <td>{{ p.gender || '—' }}</td>
              <td class="num">{{ p.mrn || '—' }}</td>
              <td>{{ p.icuAdmissionTime | date: 'yyyy-MM-dd HH:mm' }}</td>
              <td>{{ p.icuDischargeTime ? (p.icuDischargeTime | date: 'yyyy-MM-dd HH:mm') : '—' }}</td>
              <td>
                <span class="tag" [class.info]="p.cohortSource === 'icd'" [class.warning]="p.cohortSource === 'diagnosis_label'">
                  {{ sourceLabel(p.cohortSource) }}
                </span>
              </td>
              <td class="small">
                <span class="pill-row" *ngIf="icdList(p).length; else noIcd">
                  <span class="tag muted" *ngFor="let c of icdList(p).slice(0, 3)">{{ c }}</span>
                </span>
                <ng-template #noIcd><span class="muted">—</span></ng-template>
              </td>
              <td class="small muted" [title]="fullDx(p)">{{ shortDx(p) }}</td>
              <td>
                <span class="tag"
                      [class.normal]="p.status === 'invalid' || p.status === 'admitted' || p.status === 'active'"
                      [class.warning]="p.status === 'wait_discharged'"
                      [class.muted]="p.status === 'discharged'">
                  {{ statusLabel(p.status) }}
                </span>
              </td>
            </tr>
            <tr *ngIf="!items.length">
              <td colspan="10" class="empty">无匹配患者</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div class="filterbar" style="margin-top:12px; justify-content:flex-end">
      <button (click)="prev()" [disabled]="page === 0">上一页</button>
      <span class="muted small num">第 {{ page + 1 }} / {{ pages }} 页</span>
      <button (click)="next()" [disabled]="page >= pages - 1">下一页</button>
    </div>
  `,
})
export class RosterPage implements OnInit, OnDestroy {
  items: CohortPatient[] = [];
  total = 0;
  page = 0;
  size = 20;
  keyword = '';
  source = '';
  error = '';
  departments: string[] = [];
  selectedDepartments: string[] = [];
  allDepartmentsSelected = false;
  currentDept = '';
  private embedded = false;
  private smartCareListener = (event: MessageEvent): void => {
    if (event.source !== window.parent || event.origin === 'null') return;
    const data = event.data;
    if (!data || data.type !== 'SmartCare') return;
    const patient = data.patient && typeof data.patient === 'object' ? data.patient : {};
    this.currentDept = String(patient.dept || '').trim();
    if (this.currentDept) this.applyCurrentDepartment();
  };

  get pages(): number {
    return Math.max(1, Math.ceil(this.total / this.size));
  }

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    window.addEventListener('message', this.smartCareListener);
    this.embedded = window.parent !== window;
    if (this.embedded) window.parent.postMessage({ type: 'SmartCareReady' }, '*');
    this.api.cohortDepartments().subscribe({
      next: list => {
        this.departments = list || [];
        if (this.currentDept) this.applyCurrentDepartment();
        else if (!this.embedded) {
          this.allDepartmentsSelected = true;
          this.load();
        }
      },
      error: e => {
        this.error = '科室列表加载失败：' + (e?.error?.message || e?.message || e);
        if (!this.embedded) {
          this.allDepartmentsSelected = true;
          this.load();
        }
      },
    });
  }

  ngOnDestroy(): void { window.removeEventListener('message', this.smartCareListener); }

  toggleDepartment(dept: string, event: Event): void {
    const checked = (event.target as HTMLInputElement).checked;
    if (this.allDepartmentsSelected) this.selectedDepartments = [...this.departments];
    this.allDepartmentsSelected = false;
    this.selectedDepartments = checked
      ? [...new Set([...this.selectedDepartments, dept])]
      : this.selectedDepartments.filter(value => value !== dept);
    this.search();
  }

  selectAllDepartments(): void { this.allDepartmentsSelected = true; this.selectedDepartments = []; this.search(); }
  selectCurrentDepartment(): void { this.applyCurrentDepartment(); }

  private applyCurrentDepartment(): void {
    const exactName = this.departments.find(d => d.trim().toLocaleLowerCase() === this.currentDept.trim().toLocaleLowerCase());
    const selected = exactName || this.currentDept;
    this.allDepartmentsSelected = false;
    this.selectedDepartments = selected ? [selected] : [];
    this.search();
  }

  search(): void {
    this.page = 0;
    this.load();
  }

  clear(): void {
    this.keyword = '';
    this.source = '';
    this.page = 0;
    this.selectedDepartments = [];
    this.allDepartmentsSelected = true;
    this.load();
  }

  prev(): void {
    if (this.page > 0) {
      this.page--;
      this.load();
    }
  }

  next(): void {
    if (this.page < this.pages - 1) {
      this.page++;
      this.load();
    }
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

  icdList(p: CohortPatient): string[] {
    return p.sepsisIcdCodes || [];
  }

  shortDx(p: CohortPatient): string {
    return shortList(this.fullDx(p), 2);
  }

  fullDx(p: CohortPatient): string {
    const d = p.demographics as { admissionDiagnosis?: string } | undefined;
    return d?.admissionDiagnosis || '';
  }

  private load(): void {
    if (!this.allDepartmentsSelected && this.selectedDepartments.length === 0) {
      this.items = [];
      this.total = 0;
      return;
    }
    this.api.cohortList(this.keyword || undefined, this.source || undefined, this.page, this.size,
      this.allDepartmentsSelected ? undefined : this.selectedDepartments).subscribe({
      next: r => {
        this.items = r.items || [];
        this.total = r.total || 0;
        this.error = '';
      },
      error: e => (this.error = '加载失败：' + (e?.error?.message || e?.message || e)),
    });
  }
}
