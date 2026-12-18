import { Routes } from '@angular/router';
import { authGuard } from './core/auth.guard';
import { ApprovalDetailPage } from './pages/approval-detail/approval-detail';
import { ApprovalListPage } from './pages/approval-list/approval-list';
import { AuditPage } from './pages/audit/audit';
import { CallbackPage } from './pages/callback/callback';
import { LoginPage } from './pages/login/login';

export const routes: Routes = [
  {
    path: 'login',
    component: LoginPage,
    title: 'Sign in — Vetogate Approvals',
  },
  {
    path: 'callback',
    component: CallbackPage,
    title: 'Signing in — Vetogate Approvals',
  },
  {
    path: 'audit',
    component: AuditPage,
    canActivate: [authGuard],
    title: 'Audit — Vetogate Approvals',
  },
  {
    path: '',
    pathMatch: 'full',
    component: ApprovalListPage,
    canActivate: [authGuard],
    title: 'Approvals — Vetogate Approvals',
  },
  {
    path: ':id',
    component: ApprovalDetailPage,
    canActivate: [authGuard],
    title: 'Approval Details — Vetogate Approvals',
  },
  {
    path: '**',
    redirectTo: '',
  },
];
