import { Component, OnInit, OnDestroy } from '@angular/core';
import { DatePipe, NgFor, NgIf } from '@angular/common';

interface TrajectoryClass {
  class: number; training_fraction: number; training_n?: number; validation_n?: number;
  early_oriented_vital_z: number; late_oriented_vital_z: number; late_minus_early_z: number;
}

interface OutcomeByClass {
  class: number; known_outcomes_n: number; hospital_deaths: number;
  mortality_pct: number | null; icu_los_n?: number; icu_los_median_hours: number | null;
}

interface TrajectoryPilot {
  runId: string; createdAt: string | Date; generated_at: string; source_run: string; source_model_hash: string;
  n: number; train_n: number; test_n: number; train_years: string; test_years: string;
  selected_k: number; selection_rule: string; bic_comparison: Array<{
    k: number; bic: number; sizes: number[]; mean_max_posterior: number;
  }>;
  training_average_max_posterior: number; validation_average_max_posterior: number;
  class_profiles: TrajectoryClass[];
  outcomes_by_class?: OutcomeByClass[];
  early24h_prediction: {
    accuracy: number; macro_f1: number; f1_by_class: number[]; confusion_matrix: number[][];
    highest_late_vital_burden_auc: number | null; highest_late_vital_burden_sensitivity: number | null;
    brier?: number; auprc?: number | null;
    roc?: Array<{ tpr: number; fpr: number }>;
    pr?: Array<{ recall: number; precision: number }>;
    bootstrap_ci?: {
      reps?: number;
      accuracy_lo?: number; accuracy_hi?: number; accuracy_median?: number;
      auc_lo?: number; auc_hi?: number; auc_median?: number;
      auprc_lo?: number; auprc_hi?: number; auprc_median?: number;
      macro_f1_lo?: number; macro_f1_hi?: number; macro_f1_median?: number;
    };
    calibration?: Array<{
      bin: number; n: number; mean_pred: number; frac_positive: number;
      range_lo?: number; range_hi?: number;
    }>;
  };
  multi_timepoint?: Array<{
    time_hours: number; feature_cut: number; accuracy: number; macro_f1: number;
    brier?: number; auprc?: number | null; highest_late_vital_burden_auc?: number | null;
    f1_by_class?: number[]; confusion_matrix?: number[][];
    roc?: Array<{ tpr: number; fpr: number }>;
    pr?: Array<{ recall: number; precision: number }>;
  }>;
  feature_importance?: Array<{ feature: string; importance: number }>;
  pca_points?: Array<{ x: number; y: number; class: number }>;
  baseline_by_class?: Array<{
    class: number; n: number; age_median: number | null; male_pct: number | null; icd_source_pct: number | null;
  }>;
  adjusted_mortality?: {
    n: number; deaths: number; note?: string;
    terms?: Array<{ term: string; or: number; ci_low: number; ci_high: number; p: number }>;
  };
  variability_by_class?: Array<{
    class: number; n: number;
    hr_sd_median: number | null; rr_sd_median: number | null;
    map_sd_median: number | null; spo2_sd_median: number | null;
    hr_sd_0_6h_median?: number | null; hr_sd_48_72h_median?: number | null; hr_sd_0_72h_median?: number | null;
  }>;
  hr_sd_low_mortality?: {
    threshold_bpm: number; note?: string;
    low_n: number; high_n: number; low_deaths: number; high_deaths: number;
    low_mortality_pct: number | null; high_mortality_pct: number | null;
  };
  sofa_rebuild?: {
    note?: string; eligible_n?: number; windows_ge4comp?: number; cohort_n?: number;
    selected_k?: number; mean_max_posterior?: number; bic?: number; method?: string;
    train_n?: number; test_n?: number;
    random_train_n?: number; random_test_n?: number;
    vital_sofa_crosstab?: number[][]; vital_sofa_crosstab_n?: number; vital_sofa_raw_agreement?: number;
    early_prediction?: Array<{
      time_hours: number; accuracy: number; macro_f1: number;
      highest_late_vital_burden_auc?: number | null; auprc?: number | null; brier?: number | null;
    }>;
    early_prediction_random?: Array<{
      time_hours: number; accuracy: number; macro_f1: number;
      highest_late_vital_burden_auc?: number | null; auprc?: number | null; brier?: number | null;
    }>;
    classes?: Array<{
      class: number; n: number; mean_sofa_0_6h: number | null; mean_sofa_48_72h: number | null;
      known_outcomes_n?: number; hospital_deaths?: number; mortality_pct?: number | null;
    }>;
  };
  age_subgroups?: Array<{
    group: string; n: number; accuracy: number; macro_f1: number;
    auc: number | null; auprc: number | null; brier?: number;
  }>;
  permutation_importance?: Array<{ feature: string; importance: number; baseline_accuracy?: number }>;
  feature_shift?: Array<{ feature: string; train_mean: number; test_mean: number; abs_mean_diff_z: number }>;
  label_shift?: {
    train_fractions?: number[]; test_fractions?: number[]; max_abs_diff?: number; note?: string;
  };
  infection_subgroups?: Array<{
    group: string; n: number; accuracy: number; macro_f1: number;
    auc: number | null; auprc: number | null; brier?: number;
  }>;
  clinicalUseStatus: string;
}

const CLASS_COLORS = ['#2563EB', '#0891B2', '#D97706', '#7C3AED', '#DC2626'];

@Component({
  selector: 'app-trajectory-pilot',
  standalone: true,
  imports: [NgFor, NgIf, DatePipe],
  template: `
    <div class="pagehead">
      <div>
        <p class="eyebrow">科研先导分析</p>
        <h1>生命体征轨迹预测</h1>
        <p class="hint">对齐 Zhang 等 npj Digit Med 2026 的轨迹框架；本地用四窗 HR/RR/MAP/SpO₂ GMM，非 SOFA-GBTM 复现</p>
      </div>
      <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap">
        <button (click)="load()" [disabled]="loading || running">{{ loading ? '读取中…' : '刷新缓存' }}</button>
        <button class="primary" (click)="run(false)" [disabled]="running || loading">
          {{ running ? '计算中…' : (cacheFresh ? '读取缓存' : '运行分析') }}
        </button>
        <button (click)="run(true)" [disabled]="running || loading" title="忽略缓存重新计算并保存">强制重算</button>
        <a class="btn" href="/api/phenotypes/trajectory-pilot/export.csv" style="text-decoration:none"
           [class.disabled]="!result">导出 CSV</a>
      </div>
    </div>

    <p class="muted small" *ngIf="cacheNote" style="margin:0 0 8px">{{ cacheNote }}</p>
    <p class="error" *ngIf="error">{{ error }}</p>
    <p class="muted small" *ngIf="running">分析计算中…结果将写入 sepsis_registry.trajectory_pilot_run，缓存 6 小时。</p>

    <div class="tabs" *ngIf="result">
      <button class="tab" [class.active]="tab === 'overview'" (click)="tab = 'overview'">概览与轨迹</button>
      <button class="tab" [class.active]="tab === 'eval'" (click)="tab = 'eval'">预测评估</button>
      <button class="tab" [class.active]="tab === 'subgroup'" (click)="tab = 'subgroup'">变异度与亚组</button>
      <button class="tab" [class.active]="tab === 'sofa'" (click)="tab = 'sofa'">SOFA 重建</button>
      <button class="tab" [class.active]="tab === 'compare'" (click)="tab = 'compare'">对照与覆盖</button>
    </div>

    <ng-container *ngIf="result as r">
      <div *ngIf="tab === 'overview'">
      <section class="card" style="margin-bottom:14px">
        <div style="display:flex;justify-content:space-between;gap:12px;flex-wrap:wrap">
          <div>
            <h2>时间切分验证结果</h2>
            <p class="hint">生成于 {{ r.createdAt | date:'yyyy-MM-dd HH:mm:ss' }} · K={{ r.selected_k }} · 训练 {{ r.train_years }} / 验证 {{ r.test_years }}</p>
          </div>
          <span class="tag warn">{{ r.clinicalUseStatus }}</span>
        </div>
        <div class="metrics" style="margin-top:14px">
          <div class="metric"><small>总样本</small><strong class="num">{{ r.n }}</strong><span>四窗覆盖达标</span></div>
          <div class="metric"><small>训练 / 验证</small><strong class="num">{{ r.train_n }} / {{ r.test_n }}</strong><span>时间切分</span></div>
          <div class="metric"><small>准确率</small><strong class="num">{{ pct(r.early24h_prediction.accuracy) }}</strong><span>0–24h → 全72h 轨迹类</span></div>
          <div class="metric"><small>macro-F1</small><strong class="num">{{ pct(r.early24h_prediction.macro_f1) }}</strong><span>三类平均</span></div>
          <div class="metric"><small>最高负荷类 AUROC</small><strong class="num">{{ auc(r.early24h_prediction.highest_late_vital_burden_auc) }}</strong><span>one-vs-rest · 灵敏度 {{ sens(r.early24h_prediction.highest_late_vital_burden_sensitivity) }}</span></div>
          <div class="metric"><small>Brier</small><strong class="num">{{ r.early24h_prediction.brier ?? '—' }}</strong><span>多类校准（越低越好）</span></div>
          <div class="metric"><small>AUPRC</small><strong class="num">{{ r.early24h_prediction.auprc ?? '—' }}</strong><span>最高负荷类 OvR</span></div>
          <div class="metric" *ngIf="r.early24h_prediction.bootstrap_ci">
            <small>AUROC 95% CI</small>
            <strong class="num" style="font-size:18px">
              {{ ci(r.early24h_prediction.bootstrap_ci.auc_lo, r.early24h_prediction.bootstrap_ci.auc_hi) }}
            </strong>
            <span>Bootstrap {{ r.early24h_prediction.bootstrap_ci.reps }} 次</span>
          </div>
        </div>
      </section>


      <div class="grid-2" style="margin-bottom:14px">
        <section class="card">
          <h2>轨迹类别分布</h2>
          <p class="hint">对应原文 Fig.2d；本地按晚期定向生命体征负荷排序，非快速/缓慢恢复/临床恶化命名</p>
          <div style="display:flex; flex-direction:column; gap:10px; margin-top:8px">
            <div *ngFor="let c of r.class_profiles; let i = index">
              <div style="display:flex; justify-content:space-between; font-size:12px; margin-bottom:4px">
                <span><strong [style.color]="color(i)">■</strong> 类别 {{ c.class }} · 训练 {{ c.training_n ?? '—' }} 人 · 验证 {{ c.validation_n ?? '—' }} 人</span>
                <span class="num">{{ pct(c.training_fraction) }}</span>
              </div>
              <div class="bar" style="width:100%; height:12px">
                <i [style.width.%]="c.training_fraction * 100" [style.background]="color(i)"></i>
              </div>
            </div>
          </div>
        </section>

        <section class="card">
          <h2>早期 → 晚期负荷轮廓</h2>
          <p class="hint">对应原文 Fig.2b/c 的轨迹分离思想；纵轴为定向生命体征 Z（HR/RR↑、MAP/SpO₂↓）</p>
          <svg viewBox="0 0 320 180" style="width:100%; height:180px; margin-top:6px" *ngIf="r.class_profiles.length">
            <line x1="48" y1="20" x2="48" y2="150" stroke="#E5E7EB" stroke-width="1"/>
            <line x1="48" y1="150" x2="300" y2="150" stroke="#E5E7EB" stroke-width="1"/>
            <text x="48" y="168" font-size="11" fill="#9CA3AF">0–6h</text>
            <text x="270" y="168" font-size="11" fill="#9CA3AF">48–72h</text>
            <text x="8" y="28" font-size="10" fill="#9CA3AF">Z+</text>
            <text x="8" y="148" font-size="10" fill="#9CA3AF">Z−</text>
            <line x1="48" y1="85" x2="300" y2="85" stroke="#E5E7EB" stroke-dasharray="3 3"/>
            <g *ngFor="let c of r.class_profiles; let i = index">
              <line
                [attr.x1]="56" [attr.y1]="zY(c.early_oriented_vital_z)"
                [attr.x2]="292" [attr.y2]="zY(c.late_oriented_vital_z)"
                [attr.stroke]="color(i)" stroke-width="2.5" stroke-linecap="round"/>
              <circle [attr.cx]="56" [attr.cy]="zY(c.early_oriented_vital_z)" r="4" [attr.fill]="color(i)"/>
              <circle [attr.cx]="292" [attr.cy]="zY(c.late_oriented_vital_z)" r="4" [attr.fill]="color(i)"/>
              <text [attr.x]="64" [attr.y]="zY(c.early_oriented_vital_z) - 6" font-size="10" [attr.fill]="color(i)">C{{ c.class }}</text>
            </g>
          </svg>
          <div style="overflow:auto; margin-top:8px">
            <table>
              <thead><tr><th>类别</th><th>0–6h Z</th><th>48–72h Z</th><th>晚期−早期</th><th>解读</th></tr></thead>
              <tbody>
                <tr *ngFor="let c of r.class_profiles; let i = index">
                  <td><strong [style.color]="color(i)">类别 {{ c.class }}</strong></td>
                  <td class="num">{{ c.early_oriented_vital_z }}</td>
                  <td class="num">{{ c.late_oriented_vital_z }}</td>
                  <td class="num">{{ c.late_minus_early_z }}</td>
                  <td class="muted small">{{ slopeLabel(c.late_minus_early_z) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </div>

      <div class="grid-2" style="margin-bottom:14px">
        <section class="card">
          <h2>K 值比较（BIC）</h2>
          <p class="hint">对应原文 Supp.Table 10 的类数选择；主分析预设 K=3，BIC 仅描述</p>
          <div style="display:flex; align-items:flex-end; gap:16px; height:160px; padding:12px 8px 0" *ngIf="r.bic_comparison.length">
            <div *ngFor="let m of r.bic_comparison; let i = index"
                 style="flex:1; display:flex; flex-direction:column; align-items:center; gap:6px; height:100%; justify-content:flex-end">
              <span class="num small" style="font-size:11px">{{ m.bic.toFixed(0) }}</span>
              <div [style.width]="'70%'" [style.height.%]="bicBarHeight(m.bic, r.bic_comparison)"
                   [style.background]="m.k === r.selected_k ? '#2563EB' : '#93C5FD'"
                   style="border-radius:4px 4px 0 0; min-height:8px"></div>
              <span class="small" [style.font-weight]="m.k === r.selected_k ? '700' : '500'"
                    [style.color]="m.k === r.selected_k ? '#2563EB' : '#4B5563'">K={{ m.k }}</span>
            </div>
          </div>
          <div style="overflow:auto; margin-top:8px">
            <table>
              <thead><tr><th>K</th><th>BIC</th><th>训练类别人数</th><th>平均最大后验</th></tr></thead>
              <tbody>
                <tr *ngFor="let m of r.bic_comparison" [style.background]="m.k === r.selected_k ? '#EFF6FF' : ''">
                  <td><strong>K={{ m.k }}</strong><span *ngIf="m.k === r.selected_k" class="tag info" style="margin-left:6px">预设</span></td>
                  <td class="num">{{ m.bic }}</td>
                  <td>{{ m.sizes.join(' / ') }}</td>
                  <td class="num">{{ pct(m.mean_max_posterior) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section class="card">
          <h2>类别 F1（时间验证）</h2>
          <p class="hint">对应原文 Table 3 的分类表现拆解；本地仅单一时点 0–24h</p>
          <div style="display:flex; flex-direction:column; gap:12px; margin-top:12px">
            <div *ngFor="let f of r.early24h_prediction.f1_by_class; let i = index">
              <div style="display:flex; justify-content:space-between; font-size:12px; margin-bottom:4px">
                <span><strong [style.color]="color(i)">■</strong> 类别 {{ i + 1 }} F1</span>
                <span class="num">{{ pct(f) }}</span>
              </div>
              <div class="bar" style="width:100%; height:12px">
                <i [style.width.%]="f * 100" [style.background]="color(i)"></i>
              </div>
            </div>
          </div>
          <div class="metrics" style="margin-top:16px; grid-template-columns:1fr 1fr">
            <div class="metric"><small>准确率</small><strong class="num">{{ pct(r.early24h_prediction.accuracy) }}</strong></div>
            <div class="metric"><small>macro-F1</small><strong class="num">{{ pct(r.early24h_prediction.macro_f1) }}</strong></div>
          </div>
        </section>
      </div>

      <div class="grid-2" style="margin-bottom:14px">
        <section class="card">
          <h2>验证集混淆矩阵</h2>
          <p class="hint">行=真实轨迹类，列=0–24h 预测类；色深表示样本量</p>
          <div style="overflow:auto">
            <table>
              <thead>
                <tr>
                  <th>真实 \\ 预测</th>
                  <th *ngFor="let c of r.class_profiles">预测 {{ c.class }}</th>
                  <th>行合计</th>
                </tr>
              </thead>
              <tbody>
                <tr *ngFor="let row of r.early24h_prediction.confusion_matrix; let i = index">
                  <th>真实 {{ i + 1 }}</th>
                  <td *ngFor="let n of row; let j = index"
                      [style.background]="cellBg(n, maxCell(r.early24h_prediction.confusion_matrix))"
                      [style.font-weight]="i === j ? '700' : '500'"
                      class="num">{{ n }}</td>
                  <td class="num muted">{{ rowSum(row) }}</td>
                </tr>
                <tr>
                  <th>列合计</th>
                  <td *ngFor="let c of r.class_profiles; let j = index" class="num muted">{{ colSum(r.early24h_prediction.confusion_matrix, j) }}</td>
                  <td class="num"><strong>{{ r.test_n }}</strong></td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section class="card">
          <h2>验证集按类结局</h2>
          <p class="hint">粗关联，非 28 天死亡；对应原文 Table 2 的结局列</p>
          <div style="overflow:auto" *ngIf="r.outcomes_by_class?.length; else noOut">
            <table>
              <thead>
                <tr>
                  <th>类别</th><th class="num">已知结局</th><th class="num">死亡</th>
                  <th class="num">粗死亡率</th><th class="num">ICU LOS 中位(h)</th>
                </tr>
              </thead>
              <tbody>
                <tr *ngFor="let o of r.outcomes_by_class; let i = index">
                  <td><strong [style.color]="color(i)">类别 {{ o.class }}</strong></td>
                  <td class="num">{{ o.known_outcomes_n }}</td>
                  <td class="num">{{ o.hospital_deaths }}</td>
                  <td class="num">{{ o.mortality_pct == null ? '—' : o.mortality_pct + '%' }}</td>
                  <td class="num">{{ o.icu_los_median_hours ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <ng-template #noOut>
            <p class="muted small">当前结果未包含结局关联；请重新点击「运行分析」生成。</p>
          </ng-template>

          <h3 style="margin-top:16px">基线特征（验证集）</h3>
          <div style="overflow:auto" *ngIf="r.baseline_by_class?.length">
            <table>
              <thead>
                <tr><th>类别</th><th class="num">n</th><th class="num">年龄中位</th><th class="num">男性%</th><th class="num">ICD入组%</th></tr>
              </thead>
              <tbody>
                <tr *ngFor="let b of r.baseline_by_class; let i = index">
                  <td><strong [style.color]="color(i)">类别 {{ b.class }}</strong></td>
                  <td class="num">{{ b.n }}</td>
                  <td class="num">{{ b.age_median ?? '—' }}</td>
                  <td class="num">{{ b.male_pct == null ? '—' : b.male_pct + '%' }}</td>
                  <td class="num">{{ b.icd_source_pct == null ? '—' : b.icd_source_pct + '%' }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <h3 style="margin-top:16px">调整后死亡 OR（class1 参照）</h3>
          <p class="hint" *ngIf="r.adjusted_mortality?.note">{{ r.adjusted_mortality!.note }} · n={{ r.adjusted_mortality!.n }} · 死亡 {{ r.adjusted_mortality!.deaths }}</p>
          <div style="overflow:auto" *ngIf="r.adjusted_mortality?.terms?.length; else noAdj">
            <table>
              <thead>
                <tr><th>项</th><th class="num">OR</th><th class="num">95% CI</th><th class="num">P</th></tr>
              </thead>
              <tbody>
                <tr *ngFor="let t of r.adjusted_mortality!.terms">
                  <td>{{ termLabel(t.term) }}</td>
                  <td class="num"><strong>{{ t.or }}</strong></td>
                  <td class="num">{{ t.ci_low }} – {{ t.ci_high }}</td>
                  <td class="num">{{ t.p < 0.001 ? '<0.001' : t.p }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <ng-template #noAdj>
            <p class="muted small">未拟合调整模型（病例不足或字段缺失）。</p>
          </ng-template>
        </section>
      </div>

      </div>

      <div *ngIf="tab === 'eval'">
      <div class="grid-2" style="margin-bottom:14px">
        <section class="card" *ngIf="r.early24h_prediction.bootstrap_ci">
          <h2>主指标 95% CI（Bootstrap）</h2>
          <p class="hint">验证集重抽样百分位区间；对应原文报告 CI 的口径（本地生命体征轨迹类）</p>
          <table>
            <thead>
              <tr><th>指标</th><th class="num">点估计</th><th class="num">中位数</th><th class="num">95% CI</th></tr>
            </thead>
            <tbody>
              <tr>
                <td>准确率</td>
                <td class="num">{{ pct(r.early24h_prediction.accuracy) }}</td>
                <td class="num">{{ r.early24h_prediction.bootstrap_ci.accuracy_median != null ? pct(r.early24h_prediction.bootstrap_ci.accuracy_median) : '—' }}</td>
                <td class="num">{{ ci(pct2(r.early24h_prediction.bootstrap_ci.accuracy_lo), pct2(r.early24h_prediction.bootstrap_ci.accuracy_hi)) }}</td>
              </tr>
              <tr>
                <td>macro-F1</td>
                <td class="num">{{ pct(r.early24h_prediction.macro_f1) }}</td>
                <td class="num">{{ r.early24h_prediction.bootstrap_ci.macro_f1_median != null ? pct(r.early24h_prediction.bootstrap_ci.macro_f1_median) : '—' }}</td>
                <td class="num">{{ ci(pct2(r.early24h_prediction.bootstrap_ci.macro_f1_lo), pct2(r.early24h_prediction.bootstrap_ci.macro_f1_hi)) }}</td>
              </tr>
              <tr>
                <td>AUROC</td>
                <td class="num">{{ auc(r.early24h_prediction.highest_late_vital_burden_auc) }}</td>
                <td class="num">{{ r.early24h_prediction.bootstrap_ci.auc_median != null ? r.early24h_prediction.bootstrap_ci.auc_median.toFixed(3) : '—' }}</td>
                <td class="num">{{ ci(r.early24h_prediction.bootstrap_ci.auc_lo?.toFixed(3), r.early24h_prediction.bootstrap_ci.auc_hi?.toFixed(3)) }}</td>
              </tr>
              <tr>
                <td>AUPRC</td>
                <td class="num">{{ r.early24h_prediction.auprc ?? '—' }}</td>
                <td class="num">{{ r.early24h_prediction.bootstrap_ci.auprc_median?.toFixed(3) ?? '—' }}</td>
                <td class="num">{{ ci(r.early24h_prediction.bootstrap_ci.auprc_lo?.toFixed(3), r.early24h_prediction.bootstrap_ci.auprc_hi?.toFixed(3)) }}</td>
              </tr>
            </tbody>
          </table>
        </section>

        <section class="card" *ngIf="r.early24h_prediction.calibration?.length">
          <h2>校准曲线（最高负荷类）</h2>
          <p class="hint">分位箱：预测概率 vs 实际频率；对角线为完美校准</p>
          <svg viewBox="0 0 280 220" style="width:100%; height:220px">
            <rect x="40" y="10" width="220" height="180" fill="#F8FAFC" stroke="#E5E7EB"/>
            <line x1="40" y1="190" x2="260" y2="10" stroke="#CBD5E1" stroke-dasharray="4 3"/>
            <g *ngFor="let b of r.early24h_prediction.calibration">
              <circle
                [attr.cx]="40 + b.mean_pred * 220"
                [attr.cy]="190 - b.frac_positive * 180"
                r="5" fill="#2563EB" fill-opacity="0.75"/>
              <title>箱{{ b.bin }}: 预测{{ b.mean_pred }} 实际{{ b.frac_positive }} n={{ b.n }}</title>
            </g>
            <text x="130" y="210" font-size="11" fill="#6B7280" text-anchor="middle">平均预测概率</text>
            <text x="14" y="100" font-size="11" fill="#6B7280" transform="rotate(-90 14 100)" text-anchor="middle">实际频率</text>
            <text x="50" y="28" font-size="11" fill="#2563EB">虚线=完美校准</text>
          </svg>
          <table style="margin-top:4px">
            <thead>
              <tr><th>箱</th><th class="num">n</th><th class="num">平均预测</th><th class="num">实际频率</th></tr>
            </thead>
            <tbody>
              <tr *ngFor="let b of r.early24h_prediction.calibration">
                <td>{{ b.bin }}</td>
                <td class="num">{{ b.n }}</td>
                <td class="num">{{ b.mean_pred }}</td>
                <td class="num">{{ b.frac_positive }}</td>
              </tr>
            </tbody>
          </table>
        </section>
      </div>

      <section class="card" style="margin-bottom:14px" *ngIf="r.multi_timepoint?.length">
        <h2>多时点轨迹分类（类 Table 3）</h2>
        <p class="hint">用截至 t 小时的早期窗特征预测全 72h 轨迹类；对应原文 6/12/18/24h 设计的本地简化版</p>
        <div style="overflow:auto">
          <table>
            <thead>
              <tr>
                <th>时点</th><th>特征窗</th>
                <th class="num">准确率</th><th class="num">macro-F1</th>
                <th class="num">AUROC</th><th class="num">AUPRC</th><th class="num">Brier</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let m of r.multi_timepoint"
                  [style.background]="m.time_hours === 24 ? '#EFF6FF' : ''">
                <td><strong>{{ m.time_hours }}h</strong>
                  <span *ngIf="m.time_hours === 24" class="tag info" style="margin-left:6px">主分析</span>
                </td>
                <td>前 {{ m.feature_cut }} 维</td>
                <td class="num">{{ pct(m.accuracy) }}</td>
                <td class="num">{{ pct(m.macro_f1) }}</td>
                <td class="num">{{ auc(m.highest_late_vital_burden_auc ?? null) }}</td>
                <td class="num">{{ m.auprc ?? '—' }}</td>
                <td class="num">{{ m.brier ?? '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <div class="grid-2" style="margin-bottom:14px">
        <section class="card">
          <h2>ROC（最高后期负荷类 OvR）</h2>
          <p class="hint">对应原文 Fig.3a；0–24h 预测器在时间验证集上的曲线</p>
          <svg viewBox="0 0 280 220" style="width:100%; height:220px" *ngIf="r.early24h_prediction.roc?.length">
            <rect x="40" y="10" width="220" height="180" fill="#F8FAFC" stroke="#E5E7EB"/>
            <line x1="40" y1="190" x2="260" y2="10" stroke="#CBD5E1" stroke-dasharray="4 3"/>
            <polyline
              [attr.points]="rocPolyline(r.early24h_prediction.roc!)"
              fill="none" stroke="#2563EB" stroke-width="2.5"/>
            <text x="130" y="210" font-size="11" fill="#6B7280" text-anchor="middle">FPR</text>
            <text x="14" y="100" font-size="11" fill="#6B7280" transform="rotate(-90 14 100)" text-anchor="middle">TPR</text>
            <text x="50" y="28" font-size="12" fill="#2563EB" font-weight="600">
              AUROC = {{ auc(r.early24h_prediction.highest_late_vital_burden_auc) }}
            </text>
          </svg>
          <p class="muted small" *ngIf="!r.early24h_prediction.roc?.length">当前结果无 ROC 点，请重新运行分析。</p>
        </section>

        <section class="card">
          <h2>PR 曲线（最高后期负荷类 OvR）</h2>
          <p class="hint">对应原文 Fig.3b；Precision–Recall，起点 (0,1)</p>
          <svg viewBox="0 0 280 220" style="width:100%; height:220px" *ngIf="r.early24h_prediction.pr?.length">
            <rect x="40" y="10" width="220" height="180" fill="#F8FAFC" stroke="#E5E7EB"/>
            <line x1="40" y1="10" x2="40" y2="190" stroke="#E5E7EB"/>
            <line x1="40" y1="190" x2="260" y2="190" stroke="#E5E7EB"/>
            <polyline
              [attr.points]="prPolyline(r.early24h_prediction.pr!)"
              fill="none" stroke="#0891B2" stroke-width="2.5"/>
            <text x="130" y="210" font-size="11" fill="#6B7280" text-anchor="middle">Recall</text>
            <text x="14" y="100" font-size="11" fill="#6B7280" transform="rotate(-90 14 100)" text-anchor="middle">Precision</text>
            <text x="50" y="28" font-size="12" fill="#0891B2" font-weight="600">
              AUPRC = {{ r.early24h_prediction.auprc ?? '—' }}
            </text>
          </svg>
          <p class="muted small" *ngIf="!r.early24h_prediction.pr?.length">当前结果无 PR 点，请重新运行分析。</p>
        </section>
      </div>

      <section class="card" style="margin-bottom:14px" *ngIf="r.pca_points?.length">
        <h2>PCA 轨迹分离（类 Fig.2a）</h2>
        <p class="hint">16 维四窗 Z 特征前两主成分；按真实轨迹类着色</p>
        <div style="display:flex; gap:16px; flex-wrap:wrap; align-items:flex-start">
          <svg viewBox="0 0 280 220" style="width:320px; height:220px">
            <rect x="40" y="10" width="220" height="180" fill="#F8FAFC" stroke="#E5E7EB"/>
            <line x1="150" y1="10" x2="150" y2="190" stroke="#E5E7EB"/>
            <line x1="40" y1="100" x2="260" y2="100" stroke="#E5E7EB"/>
            <circle *ngFor="let p of r.pca_points"
                    [attr.cx]="pcaX(p.x)" [attr.cy]="pcaY(p.y)" r="2.5"
                    [attr.fill]="color(p.class - 1)" fill-opacity="0.55"/>
            <text x="130" y="210" font-size="11" fill="#6B7280" text-anchor="middle">PC1</text>
            <text x="14" y="100" font-size="11" fill="#6B7280" transform="rotate(-90 14 100)" text-anchor="middle">PC2</text>
          </svg>
          <div class="pill-row">
            <span class="tag" *ngFor="let c of r.class_profiles; let i = index"
                  [style.background]="color(i) + '22'" [style.color]="color(i)" [style.border-color]="color(i)">
              类别 {{ c.class }}
            </span>
          </div>
        </div>
      </section>

      <section class="card" style="margin-bottom:14px" *ngIf="r.feature_importance?.length">
        <h2>特征重要性（0–24h softmax |w|）</h2>
        <p class="hint">对应原文 SHAP 思想的本地简化：跨类平均绝对权重；非树模型 SHAP，不可与原文 SHAP 值横向比较</p>
        <div style="display:flex; flex-direction:column; gap:8px; margin-top:8px">
          <div *ngFor="let f of r.feature_importance; let i = index">
            <div style="display:flex; justify-content:space-between; font-size:12px; margin-bottom:3px">
              <span>{{ f.feature }}</span>
              <span class="num">{{ f.importance.toFixed(4) }}</span>
            </div>
            <div class="bar" style="width:100%; height:10px">
              <i [style.width.%]="impWidth(f.importance, r.feature_importance!)" [style.background]="color(i)"></i>
            </div>
          </div>
        </div>
      </section>

      </div>

      <div *ngIf="tab === 'subgroup'">
      <div class="grid-2" style="margin-bottom:14px">
        <section class="card">
          <h2>按类生理变异度（SD）</h2>
          <p class="hint">对应原文 Table 2「Physiological Variability」；验证集 T0 后床旁序列，0–24h 窗样本标准差中位数</p>
          <div style="overflow:auto" *ngIf="r.variability_by_class?.length; else noVar">
            <table>
              <thead>
                <tr>
                  <th>类别</th><th class="num">n</th>
                  <th class="num">HR SD</th><th class="num">RR SD</th>
                  <th class="num">MAP SD</th><th class="num">SpO₂ SD</th>
                  <th class="num">HR 0–6h</th><th class="num">HR 48–72h</th>
                </tr>
              </thead>
              <tbody>
                <tr *ngFor="let v of r.variability_by_class; let i = index">
                  <td><strong [style.color]="color(i)">类别 {{ v.class }}</strong></td>
                  <td class="num">{{ v.n }}</td>
                  <td class="num">{{ v.hr_sd_median ?? '—' }}</td>
                  <td class="num">{{ v.rr_sd_median ?? '—' }}</td>
                  <td class="num">{{ v.map_sd_median ?? '—' }}</td>
                  <td class="num">{{ v.spo2_sd_median ?? '—' }}</td>
                  <td class="num">{{ v.hr_sd_0_6h_median ?? '—' }}</td>
                  <td class="num">{{ v.hr_sd_48_72h_median ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <ng-template #noVar>
            <p class="muted small">当前结果无变异度；请重新点击「运行分析」。</p>
          </ng-template>
        </section>

        <section class="card">
          <h2>低 HR 变异度与死亡</h2>
          <p class="hint">对应原文 HR SD&lt;10 bpm → 调整 HR 2.17；本地为 0–24h 粗死亡率、未调整</p>
          <ng-container *ngIf="r.hr_sd_low_mortality as h; else noHr">
            <div class="metrics" style="grid-template-columns:1fr 1fr">
              <div class="metric">
                <small>HR SD &lt; {{ h.threshold_bpm }} bpm</small>
                <strong class="num">{{ h.low_mortality_pct == null ? '—' : h.low_mortality_pct + '%' }}</strong>
                <span>死亡 {{ h.low_deaths }}/{{ h.low_n }}</span>
              </div>
              <div class="metric">
                <small>HR SD ≥ {{ h.threshold_bpm }} bpm</small>
                <strong class="num">{{ h.high_mortality_pct == null ? '—' : h.high_mortality_pct + '%' }}</strong>
                <span>死亡 {{ h.high_deaths }}/{{ h.high_n }}</span>
              </div>
            </div>
            <p class="muted small">{{ h.note }}</p>
          </ng-container>
          <ng-template #noHr>
            <p class="muted small">当前结果无 HR SD 分层；请重新运行分析。</p>
          </ng-template>
        </section>
      </div>

      <section class="card" style="margin-bottom:14px" *ngIf="r.age_subgroups?.length || r.infection_subgroups?.length">
        <h2>亚组表现（0–24h 生命体征预测）</h2>
        <p class="hint">年龄 / 感染源关键词分桶；对应原文亚组分析（本地非临床核定感染源）</p>
        <div class="grid-2" style="margin-top:8px">
          <div *ngIf="r.age_subgroups?.length">
            <h3>年龄</h3>
            <table>
              <thead>
                <tr><th>组</th><th class="num">n</th><th class="num">准确率</th><th class="num">AUROC</th><th class="num">AUPRC</th></tr>
              </thead>
              <tbody>
                <tr *ngFor="let g of r.age_subgroups">
                  <td><strong>{{ g.group }}</strong></td>
                  <td class="num">{{ g.n }}</td>
                  <td class="num">{{ pct(g.accuracy) }}</td>
                  <td class="num">{{ auc(g.auc) }}</td>
                  <td class="num">{{ g.auprc ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div *ngIf="r.infection_subgroups?.length">
            <h3>感染源（关键词）</h3>
            <table>
              <thead>
                <tr><th>组</th><th class="num">n</th><th class="num">准确率</th><th class="num">AUROC</th><th class="num">AUPRC</th></tr>
              </thead>
              <tbody>
                <tr *ngFor="let g of r.infection_subgroups">
                  <td><strong>{{ g.group }}</strong></td>
                  <td class="num">{{ g.n }}</td>
                  <td class="num">{{ pct(g.accuracy) }}</td>
                  <td class="num">{{ auc(g.auc) }}</td>
                  <td class="num">{{ g.auprc ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <div class="grid-2" style="margin-bottom:14px">
        <section class="card" *ngIf="r.permutation_importance?.length">
          <h2>置换重要性（0–24h）</h2>
          <p class="hint">打乱单特征后验证准确率下降；比 |w| 更接近因果扰动（仍非 SHAP）</p>
          <div style="display:flex; flex-direction:column; gap:8px; margin-top:8px">
            <div *ngFor="let f of r.permutation_importance; let i = index">
              <div style="display:flex; justify-content:space-between; font-size:12px; margin-bottom:3px">
                <span>{{ f.feature }}</span>
                <span class="num">Δacc {{ f.importance.toFixed(4) }}</span>
              </div>
              <div class="bar" style="width:100%; height:10px">
                <i [style.width.%]="permWidth(f.importance, r.permutation_importance!)" [style.background]="color(i)"></i>
              </div>
            </div>
          </div>
        </section>

        <section class="card" *ngIf="r.feature_shift?.length || r.label_shift">
          <h2>训练 / 验证分布偏移</h2>
          <p class="hint">解释时间验证变差：特征均值差（train-SD 单位）与轨迹类占比变化</p>
          <p class="muted small" *ngIf="r.label_shift">
            {{ r.label_shift.note }} · max |Δ占比| = <strong>{{ r.label_shift.max_abs_diff }}</strong><br>
            train {{ labelPct(r.label_shift.train_fractions) }} →
            test {{ labelPct(r.label_shift.test_fractions) }}
          </p>
          <table *ngIf="r.feature_shift?.length" style="margin-top:8px">
            <thead>
              <tr><th>特征</th><th class="num">train 均值</th><th class="num">test 均值</th><th class="num">|Δ|/SD</th></tr>
            </thead>
            <tbody>
              <tr *ngFor="let s of (r.feature_shift || []).slice(0, 8)">
                <td>{{ s.feature }}</td>
                <td class="num">{{ s.train_mean }}</td>
                <td class="num">{{ s.test_mean }}</td>
                <td class="num" [style.color]="s.abs_mean_diff_z >= 0.3 ? '#DC2626' : '#111827'">
                  {{ s.abs_mean_diff_z }}
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </div>
      </div>

      <div *ngIf="tab === 'compare'">
      <section class="card" style="margin-bottom:14px">
        <h2>与原文对照</h2>
        <p class="hint">Zhang R, et al. npj Digit Med 2026;9:385 · DOI 10.1038/s41746-026-02565-x</p>
        <div style="overflow:auto">
          <table>
            <thead>
              <tr>
                <th>原文模块</th>
                <th>原文设定 / 结果</th>
                <th>本地现状</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr>
                <td>队列与验证</td>
                <td>开发 2,843 · 时间验证 1,213 · MIMIC-III 25,633 · eICU 18,247</td>
                <td>队列 2,843 与开发规模一致；时间验证为本地 2025–2026 {{ r.test_n }} 人；无 MIMIC/eICU</td>
                <td><span class="tag warning">部分</span></td>
              </tr>
              <tr>
                <td>轨迹定义</td>
                <td>SOFA 纵向 GBTM 三类：快速恢复 41.5% / 缓慢恢复 36.4% / 临床恶化 22.1%</td>
                <td *ngIf="r.sofa_rebuild?.classes?.length">
                  已从原始分项重建四窗 SOFA 并 GMM K=3（{{ r.sofa_rebuild!.eligible_n }} 人）；见下方 SOFA 轨迹卡
                </td>
                <td *ngIf="!r.sofa_rebuild?.classes?.length">仍以生命体征 GMM 为主；SOFA 重建见下方</td>
                <td>
                  <span class="tag info" *ngIf="r.sofa_rebuild?.classes?.length">已重建</span>
                  <span class="tag warning" *ngIf="!r.sofa_rebuild?.classes?.length">部分</span>
                </td>
              </tr>
              <tr>
                <td>类数选择</td>
                <td>K=2–5 BIC，三类最优 BIC=12,541，平均后验 0.89</td>
                <td>K=2–5 BIC 已报告；预设 K=3；训练后验 {{ pct(r.training_average_max_posterior) }}</td>
                <td><span class="tag info">已有</span></td>
              </tr>
              <tr>
                <td>早期预测任务</td>
                <td>多时点轨迹分类 6/12/18/24h；恶化二分类 AUROC 0.92/0.89/0.84/0.77</td>
                <td>单时点 0–24h→全72h 轨迹类：Acc {{ pct(r.early24h_prediction.accuracy) }}，最高负荷类 AUROC {{ auc(r.early24h_prediction.highest_late_vital_burden_auc) }}</td>
                <td><span class="tag warning">简化版</span></td>
              </tr>
              <tr>
                <td>多时点性能表 (Table 3)</td>
                <td>6h→24h AUROC 0.79→0.84（开发）等四队列</td>
                <td *ngIf="r.multi_timepoint?.length">
                  本地 6/24/48h：Acc {{ multiSummary(r.multi_timepoint!, 'accuracy') }}；AUROC {{ multiSummary(r.multi_timepoint!, 'highest_late_vital_burden_auc') }}
                </td>
                <td *ngIf="!r.multi_timepoint?.length">待重新运行</td>
                <td><span class="tag info" *ngIf="r.multi_timepoint?.length">已有</span><span class="tag danger" *ngIf="!r.multi_timepoint?.length">缺失</span></td>
              </tr>
              <tr>
                <td>ROC / 校准</td>
                <td>Fig.3a ROC + Brier 0.098–0.118</td>
                <td *ngIf="r.early24h_prediction.roc?.length">
                  已有 OvR ROC；Brier {{ r.early24h_prediction.brier ?? '—' }}
                </td>
                <td *ngIf="!r.early24h_prediction.roc?.length">待重新运行</td>
                <td><span class="tag info" *ngIf="r.early24h_prediction.roc?.length">已有</span><span class="tag danger" *ngIf="!r.early24h_prediction.roc?.length">缺失</span></td>
              </tr>
              <tr>
                <td>恶化二分类 (Table 4)</td>
                <td>AUROC / AUPRC / Brier / 提前量 17.6h</td>
                <td>无经临床定义的恶化终点与提前量评估</td>
                <td><span class="tag danger">缺失</span></td>
              </tr>
              <tr>
                <td>特征重要性</td>
                <td>SHAP：乳酸清除、HR 变异度、SOFA 趋势等</td>
                <td *ngIf="r.feature_importance?.length">
                  0–24h softmax |w| Top：{{ r.feature_importance![0]?.feature }} 等；非 SHAP
                </td>
                <td *ngIf="!r.feature_importance?.length">待重新运行</td>
                <td><span class="tag warning" *ngIf="r.feature_importance?.length">简化版</span><span class="tag danger" *ngIf="!r.feature_importance?.length">缺失</span></td>
              </tr>
              <tr>
                <td>PCA 分离</td>
                <td>Fig.2a 按轨迹组 PCA</td>
                <td *ngIf="r.pca_points?.length">16 维四窗 PCA 散点已生成</td>
                <td *ngIf="!r.pca_points?.length">待重新运行</td>
                <td><span class="tag info" *ngIf="r.pca_points?.length">已有</span><span class="tag danger" *ngIf="!r.pca_points?.length">缺失</span></td>
              </tr>
              <tr>
                <td>生理变异度</td>
                <td>HR SD&lt;10 bpm → 调整 HR 2.17 等</td>
                <td *ngIf="r.variability_by_class?.length">
                  已按类输出 HR/RR/MAP/SpO₂ SD 中位数；HR&lt;10 粗死亡率 {{ r.hr_sd_low_mortality?.low_mortality_pct ?? '—' }}% vs ≥10 {{ r.hr_sd_low_mortality?.high_mortality_pct ?? '—' }}%（未调整）
                </td>
                <td *ngIf="!r.variability_by_class?.length">待重新运行</td>
                <td><span class="tag info" *ngIf="r.variability_by_class?.length">已有</span><span class="tag danger" *ngIf="!r.variability_by_class?.length">缺失</span></td>
              </tr>
              <tr>
                <td>按类结局 (Table 2)</td>
                <td>三类 28 天死亡 8.2% / 19.6% / 42.8%；基线年龄等</td>
                <td *ngIf="r.outcomes_by_class?.length">
                  粗医院死亡 {{ outcomeSummary(r.outcomes_by_class!) }}；基线与调整 OR 见上表
                </td>
                <td *ngIf="!r.outcomes_by_class?.length">运行后可输出</td>
                <td><span class="tag warning">部分</span></td>
              </tr>
              <tr>
                <td>临床实施影响</td>
                <td>ICU LOS −1.8d · 通气 −2.3d · 28 天死亡 −5.7%</td>
                <td>无实施前后对照或 PSM</td>
                <td><span class="tag danger">缺失</span></td>
              </tr>
              <tr>
                <td>外部验证与 SHAP/亚组</td>
                <td>MIMIC/eICU、感染源/年龄/SOFA 亚组</td>
                <td *ngIf="r.age_subgroups?.length || r.infection_subgroups?.length">
                  无外部库；年龄{{ r.age_subgroups?.length ? '✓' : '✗' }} · 感染源关键词{{ r.infection_subgroups?.length ? '✓' : '✗' }}
                </td>
                <td *ngIf="!r.age_subgroups?.length && !r.infection_subgroups?.length">无外部库；亚组待运行</td>
                <td><span class="tag warning" *ngIf="r.age_subgroups?.length || r.infection_subgroups?.length">部分</span><span class="tag danger" *ngIf="!r.age_subgroups?.length && !r.infection_subgroups?.length">缺失</span></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      </div>

      <div *ngIf="tab === 'sofa'">
      <section class="card" style="margin-bottom:14px" *ngIf="r.sofa_rebuild">
        <h2>SOFA 原始分项重建轨迹</h2>
        <p class="hint">{{ r.sofa_rebuild.note }}</p>
        <div class="metrics" style="grid-template-columns:repeat(auto-fit,minmax(140px,1fr))">
          <div class="metric"><small>合格人数</small><strong class="num">{{ r.sofa_rebuild.eligible_n ?? 0 }}</strong><span>≥3 窗且每窗 ≥4/6 分项</span></div>
          <div class="metric"><small>合格窗口数</small><strong class="num">{{ r.sofa_rebuild.windows_ge4comp ?? 0 }}</strong><span>≥4 分项的窗口</span></div>
          <div class="metric"><small>GMM K</small><strong class="num">{{ r.sofa_rebuild.selected_k ?? '—' }}</strong><span>平均后验 {{ r.sofa_rebuild.mean_max_posterior != null ? pct(r.sofa_rebuild.mean_max_posterior) : '—' }}</span></div>
          <div class="metric"><small>覆盖分母</small><strong class="num">{{ r.sofa_rebuild.cohort_n ?? '—' }}</strong><span>有 T0 的分析患者</span></div>
        </div>
        <div style="overflow:auto" *ngIf="r.sofa_rebuild.classes?.length">
          <table>
            <thead>
              <tr>
                <th>SOFA 类</th><th class="num">n</th>
                <th class="num">0–6h SOFA</th><th class="num">48–72h SOFA</th>
                <th class="num">已知结局</th><th class="num">死亡</th><th class="num">粗死亡率</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let c of r.sofa_rebuild.classes; let i = index">
                <td><strong [style.color]="color(i)">类 {{ c.class }}</strong>
                  <span class="muted small" style="margin-left:6px">{{ sofaSlope(c) }}</span>
                </td>
                <td class="num">{{ c.n }}</td>
                <td class="num">{{ c.mean_sofa_0_6h ?? '—' }}</td>
                <td class="num">{{ c.mean_sofa_48_72h ?? '—' }}</td>
                <td class="num">{{ c.known_outcomes_n ?? '—' }}</td>
                <td class="num">{{ c.hospital_deaths ?? '—' }}</td>
                <td class="num">{{ c.mortality_pct == null ? '—' : c.mortality_pct + '%' }}</td>
              </tr>
            </tbody>
          </table>
          <p class="muted small" style="margin-top:8px">{{ r.sofa_rebuild.method }}</p>
        </div>
        <p class="muted small" *ngIf="!r.sofa_rebuild.classes?.length">合格样本不足或 GMM 失败，未输出 SOFA 类。</p>

        <div style="display:flex; gap:16px; flex-wrap:wrap; margin-top:14px" *ngIf="r.sofa_rebuild.early_prediction?.length || r.sofa_rebuild.vital_sofa_crosstab?.length">
          <div style="flex:1; min-width:260px" *ngIf="r.sofa_rebuild.early_prediction?.length">
            <h3>早期 SOFA → 全72h SOFA 类（类 Table 3）</h3>
            <p class="hint">时间切分 train {{ r.sofa_rebuild.train_n }} / test {{ r.sofa_rebuild.test_n }} · 随机切分 {{ r.sofa_rebuild.random_train_n ?? '—' }}/{{ r.sofa_rebuild.random_test_n ?? '—' }}</p>
            <table>
              <thead>
                <tr>
                  <th>切分</th><th>时点</th>
                  <th class="num">准确率</th><th class="num">macro-F1</th>
                  <th class="num">AUROC</th><th class="num">AUPRC</th>
                </tr>
              </thead>
              <tbody>
                <tr *ngFor="let m of r.sofa_rebuild.early_prediction">
                  <td><span class="tag info">时间</span></td>
                  <td><strong>{{ m.time_hours }}h</strong></td>
                  <td class="num">{{ pct(m.accuracy) }}</td>
                  <td class="num">{{ pct(m.macro_f1) }}</td>
                  <td class="num">{{ auc(m.highest_late_vital_burden_auc ?? null) }}</td>
                  <td class="num">{{ m.auprc ?? '—' }}</td>
                </tr>
                <tr *ngFor="let m of r.sofa_rebuild.early_prediction_random">
                  <td><span class="tag muted">随机</span></td>
                  <td><strong>{{ m.time_hours }}h</strong></td>
                  <td class="num">{{ pct(m.accuracy) }}</td>
                  <td class="num">{{ pct(m.macro_f1) }}</td>
                  <td class="num">{{ auc(m.highest_late_vital_burden_auc ?? null) }}</td>
                  <td class="num">{{ m.auprc ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
            <p class="muted small" style="margin-top:6px">对照原文「随机 AUC vs 时间 AUC」敏感性；时间切分训练样本偏少时两者差距会放大。</p>
          </div>
          <div style="flex:1; min-width:260px" *ngIf="r.sofa_rebuild.vital_sofa_crosstab?.length">
            <h3>生命体征轨迹 × SOFA 轨迹</h3>
            <p class="hint">重叠 n={{ r.sofa_rebuild.vital_sofa_crosstab_n }} · 对角一致率 {{ r.sofa_rebuild.vital_sofa_raw_agreement ?? '—' }}%（未做最优置换）</p>
            <table>
              <thead>
                <tr><th>生命体征 \ SOFA</th><th>S1</th><th>S2</th><th>S3</th></tr>
              </thead>
              <tbody>
                <tr *ngFor="let row of r.sofa_rebuild.vital_sofa_crosstab; let i = index">
                  <th>V{{ i + 1 }}</th>
                  <td *ngFor="let n of row; let j = index"
                      [style.background]="i === j ? 'rgba(37,99,235,0.25)' : ''"
                      [style.font-weight]="i === j ? '700' : '400'"
                      class="num">{{ n }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <section class="card">
        <h2>本地数据覆盖</h2>
        <div class="metrics" style="margin-top:10px">
          <div class="metric"><small>重建合格 ≥3 窗</small><strong class="num">{{ r.sofa_rebuild?.eligible_n ?? '—' }}</strong><span>原始分项 ≥4/6</span></div>
          <div class="metric"><small>合格窗口数</small><strong class="num">{{ r.sofa_rebuild?.windows_ge4comp ?? '—' }}</strong><span>≥4 分项</span></div>
          <div class="metric"><small>覆盖分母</small><strong class="num">{{ r.sofa_rebuild?.cohort_n ?? r.n }}</strong><span>有 T0 分析患者</span></div>
          <div class="metric"><small>生命体征分析集</small><strong class="num">{{ r.n }}</strong><span>四窗覆盖达标</span></div>
        </div>
        <p class="muted small" style="margin-top:8px">
          系统 score 表稀疏 SOFA 的历史统计（约 199 人 ≥1 窗）见 analysis/sofa_trajectory_eligibility.csv，不在页面写死。
          原文完整链路仍需：独立时间验证队列、预先定义恶化终点、多时点评估完善、真 SHAP、外部验证。
          当前 SOFA 重建为方法学先导，不可与原文 AUROC 横向比较或用于临床。
        </p>
        <p style="margin-top:10px">
          <a href="https://doi.org/10.1038/s41746-026-02565-x" target="_blank" rel="noopener">打开原文 DOI</a>
        </p>
      </section>
      </div>
    </ng-container>

    <section class="card" *ngIf="!result && !loading && !running">
      <h2>尚无先导结果</h2>
      <p class="hint">点击右上角「运行分析」生成图表与对照表。</p>
    </section>
  `,
})
export class TrajectoryPilotPage implements OnInit, OnDestroy {
  result: TrajectoryPilot | null = null;
  loading = false;
  running = false;
  error = '';
  cacheNote = '';
  cacheFresh = false;
  tab: 'overview' | 'eval' | 'subgroup' | 'sofa' | 'compare' = 'overview';
  private refreshTimer: ReturnType<typeof setInterval> | null = null;

  ngOnInit(): void {
    this.load();
    // 每 5 分钟自动拉取缓存结果（不触发重算）
    this.refreshTimer = setInterval(() => {
      if (!this.running && !this.loading) this.load(true);
    }, 5 * 60 * 1000);
  }

  ngOnDestroy(): void {
    if (this.refreshTimer) clearInterval(this.refreshTimer);
  }

  pct(value: number): string { return `${(value * 100).toFixed(1)}%`; }
  pct2(value?: number | null): string | null { return value == null ? null : `${(value * 100).toFixed(1)}%`; }
  auc(value: number | null): string { return value == null ? '—' : value.toFixed(3); }
  ci(lo?: string | number | null, hi?: string | number | null): string {
    if (lo == null || hi == null || lo === '—' || hi === '—') return '—';
    return `${lo} – ${hi}`;
  }
  sens(value: number | null): string { return value == null ? '—' : value.toFixed(3); }
  color(i: number): string { return CLASS_COLORS[i % CLASS_COLORS.length]; }

  zY(z: number): number {
    // map z ∈ [-1.2, 1.2] → y ∈ [140, 30]
    const clamped = Math.max(-1.2, Math.min(1.2, z));
    return 85 - clamped * (110 / 2.4);
  }

  slopeLabel(delta: number): string {
    if (delta > 0.08) return '晚期负荷升高';
    if (delta < -0.08) return '晚期负荷下降';
    return '早晚大致持平';
  }

  bicBarHeight(bic: number, rows: Array<{ bic: number }>): number {
    if (!rows.length) return 20;
    const bics = rows.map(r => r.bic);
    const min = Math.min(...bics);
    const max = Math.max(...bics);
    if (max === min) return 60;
    // lower BIC is better → taller bar for better fit relative display inverted
    const score = 1 - (bic - min) / (max - min);
    return 20 + score * 70;
  }

  maxCell(cm: number[][]): number {
    let m = 1;
    for (const row of cm) for (const n of row) if (n > m) m = n;
    return m;
  }

  cellBg(n: number, max: number): string {
    const t = n / max;
    const alpha = 0.12 + t * 0.55;
    return `rgba(37, 99, 235, ${alpha.toFixed(3)})`;
  }

  rowSum(row: number[]): number { return row.reduce((a, b) => a + b, 0); }

  colSum(cm: number[][], j: number): number {
    return cm.reduce((s, row) => s + (row[j] || 0), 0);
  }

  rocPolyline(points: Array<{ tpr: number; fpr: number }>): string {
    return points.map(p => `${40 + p.fpr * 220},${190 - p.tpr * 180}`).join(' ');
  }

  prPolyline(points: Array<{ recall: number; precision: number }>): string {
    // x: recall 0→1 maps 40→260; y: precision 0→1 maps 190→10
    return points.map(p => `${40 + p.recall * 220},${190 - p.precision * 180}`).join(' ');
  }

  pcaX(x: number): number {
    // clip to [-4,4] → [45,255]
    const c = Math.max(-4, Math.min(4, x));
    return 150 + (c / 4) * 105;
  }

  pcaY(y: number): number {
    const c = Math.max(-4, Math.min(4, y));
    return 100 - (c / 4) * 85;
  }

  impWidth(v: number, rows: Array<{ importance: number }>): number {
    const max = Math.max(...rows.map(r => r.importance), 1e-9);
    return Math.max(4, (v / max) * 100);
  }

  multiSummary(rows: Array<Record<string, unknown>>, key: string): string {
    return rows.map(m => `${m['time_hours']}h=${typeof m[key] === 'number' ? (m[key] as number).toFixed(3) : '—'}`).join(' · ');
  }

  termLabel(term: string): string {
    const map: Record<string, string> = {
      intercept: '截距',
      class2_vs1: '类别2 vs 1',
      class3_vs1: '类别3 vs 1',
      age_per_SD: '年龄（每 SD）',
      male: '男性',
      ICD_vs_label: 'ICD入组 vs 标签',
    };
    return map[term] || term;
  }

  outcomeSummary(rows: OutcomeByClass[]): string {
    return rows.map(o => `C${o.class} ${o.mortality_pct ?? '—'}%`).join(' · ');
  }

  ageSummary(rows: Array<{ group: string; n: number; auc: number | null }>): string {
    return rows.map(g => `${g.group} n=${g.n} AUROC=${g.auc == null ? '—' : g.auc.toFixed(3)}`).join(' · ');
  }

  permWidth(v: number, rows: Array<{ importance: number }>): number {
    const max = Math.max(...rows.map(r => Math.max(r.importance, 0)), 1e-9);
    return Math.max(4, (Math.max(v, 0) / max) * 100);
  }

  labelPct(fr?: number[]): string {
    if (!fr?.length) return '—';
    return fr.map((f, i) => `C${i + 1} ${(f * 100).toFixed(1)}%`).join(' · ');
  }

  sofaSlope(c: { mean_sofa_0_6h: number | null; mean_sofa_48_72h: number | null }): string {
    if (c.mean_sofa_0_6h == null || c.mean_sofa_48_72h == null) return '';
    const d = c.mean_sofa_48_72h - c.mean_sofa_0_6h;
    if (d <= -1) return 'SOFA 下降（恢复向）';
    if (d >= 1) return 'SOFA 上升（恶化向）';
    return 'SOFA 大致持平';
  }

  load(silent = false): void {
    if (!silent) this.loading = true;
    this.error = '';
    fetch('/api/phenotypes/trajectory-pilot/latest')
      .then(r => { if (!r.ok) throw new Error(`HTTP ${r.status}`); return r.json(); })
      .then((d: TrajectoryPilot & { ageMinutes?: number; cacheFresh?: boolean; fromCache?: boolean }) => {
        if (d?.runId) {
          this.result = d;
          this.cacheFresh = !!d.cacheFresh;
          if (d.cacheFresh) {
            const age = d.ageMinutes != null ? `${d.ageMinutes} 分钟前` : '已缓存';
            this.cacheNote = `结果缓存于 sepsis_registry.trajectory_pilot_run（${age}，TTL 6h）；每 5 分钟自动刷新，无需重算。`;
          } else {
            this.cacheNote = '缓存已过期，点「强制重算」或「运行分析」更新。';
          }
        } else {
          this.result = null;
          this.cacheNote = '';
        }
      })
      .catch(e => { if (!silent) this.error = '读取轨迹先导结果失败：' + (e?.message || e); })
      .finally(() => { if (!silent) this.loading = false; });
  }

  run(force = false): void {
    this.running = true; this.error = '';
    const qs = force ? '?force=true' : '';
    fetch('/api/phenotypes/trajectory-pilot/run' + qs, { method: 'POST' })
      .then(r => r.json().then(d => {
        if (!r.ok) throw new Error(d?.message || d?.error || `HTTP ${r.status}`);
        return d;
      }))
      .then((d: TrajectoryPilot & { fromCache?: boolean; cacheNote?: string; busy?: boolean; message?: string; cacheFresh?: boolean }) => {
        if (d?.busy) {
          this.cacheNote = d.message || '计算进行中，请稍候';
          return;
        }
        if (d?.runId) {
          this.result = d;
          // 刚强制重算落库 → 视为新鲜；命中缓存 → 跟随后端 cacheFresh
          this.cacheFresh = d.fromCache ? !!d.cacheFresh : true;
          this.cacheNote = d.cacheNote
            || (d.fromCache
              ? '已读取缓存结果'
              : '已重新计算并保存至 sepsis_registry.trajectory_pilot_run');
        }
      })
      .catch(e => this.error = '轨迹分析失败：' + (e?.message || e))
      .finally(() => this.running = false);
  }
}
