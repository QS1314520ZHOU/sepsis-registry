import { Routes } from '@angular/router';
import { OverviewPage } from '../pages/overview.page';
import { RosterPage } from '../pages/roster.page';
import { QualityPage } from '../pages/quality.page';
import { ExportPage } from '../pages/export.page';
import { PatientDetailPage } from '../pages/patient-detail.page';
import { PhenotypesPage } from '../pages/phenotypes.page';
import { TrajectoryPilotPage } from '../pages/trajectory-pilot.page';

export const routes: Routes = [
  { path: '', redirectTo: 'overview', pathMatch: 'full' },
  { path: 'overview', component: OverviewPage },
  { path: 'roster', component: RosterPage },
  { path: 'quality', component: QualityPage },
  { path: 'export', component: ExportPage },
  { path: 'export/quick', component: ExportPage },
  { path: 'export/template', component: ExportPage },
  { path: 'phenotypes', component: PhenotypesPage },
  { path: 'trajectory-pilot', component: TrajectoryPilotPage },
  { path: 'patients/:id', component: PatientDetailPage },
  { path: '**', redirectTo: 'overview' },
];
