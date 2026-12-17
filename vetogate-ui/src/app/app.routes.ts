import { Routes } from '@angular/router';
import { authGuard } from './core/auth.guard';
import { ApprovalDetailPage } from './pages/approval-detail/approval-detail';
import { ApprovalListPage } from './pages/approval-list/approval-list';
import { LoginPage } from './pages/login/login';

export const routes: Routes = [
  {
    path: 'login',
    component: LoginPage,
    title: 'Giriş — Vetogate Onay',
  },
  {
    path: '',
    pathMatch: 'full',
    component: ApprovalListPage,
    canActivate: [authGuard],
    title: 'Onaylar — Vetogate Onay',
  },
  {
    path: ':id',
    component: ApprovalDetailPage,
    canActivate: [authGuard],
    title: 'Onay Detayı — Vetogate Onay',
  },
  {
    path: '**',
    redirectTo: '',
  },
];
