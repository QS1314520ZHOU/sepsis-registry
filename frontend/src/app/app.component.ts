import { Component } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <div class="shell">
      <aside class="sidebar">
        <div class="brand">
          脓毒症专病库
          <small>患者队列 · 检验 · 用药 · 结局</small>
        </div>

        <div class="nav-group">临床数据</div>
        <a class="nav-item" routerLink="/overview" routerLinkActive="active">
          <span>◎</span> 队列总览
        </a>
        <a class="nav-item" routerLink="/roster" routerLinkActive="active">
          <span>☰</span> 患者名册
        </a>
        <a class="nav-item" routerLink="/quality" routerLinkActive="active">
          <span>✓</span> 数据质量
        </a>

        <div class="nav-group">科研分析</div>
        <a class="nav-item" routerLink="/phenotypes" routerLinkActive="active">
          <span>◉</span> 动态分型
        </a>
        <a class="nav-item" routerLink="/trajectory-pilot" routerLinkActive="active">
          <span>⌁</span> 轨迹预测
          <small class="nav-badge">先导</small>
        </a>

        <div class="nav-group">数据服务</div>
        <a class="nav-item" routerLink="/export/quick" routerLinkActive="active" [routerLinkActiveOptions]="{exact: true}">
          <span>⤓</span> 快捷导出
        </a>
        <a class="nav-item" routerLink="/export/template" routerLinkActive="active" [routerLinkActiveOptions]="{exact: true}">
          <span>▦</span> 模板导出
        </a>
      </aside>
      <main class="main">
        <router-outlet />
      </main>
    </div>
  `,
})
export class AppComponent {}