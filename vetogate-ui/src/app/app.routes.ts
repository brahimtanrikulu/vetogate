import { Routes } from '@angular/router';
import { authGuard } from './core/auth.guard';
import { ApprovalDetailPage } from './pages/approval-detail/approval-detail';
import { ApprovalListPage } from './pages/approval-list/approval-list';
import { NoSelection } from './pages/approval-list/no-selection';
import { AuditPage } from './pages/audit/audit';
import { CallbackPage } from './pages/callback/callback';
import { LoginPage } from './pages/login/login';

export const routes: Routes = [
  {
    path: 'login',
    component: LoginPage,
    title: 'Sign in · Vetogate Approvals',
  },
  {
    path: 'callback',
    component: CallbackPage,
    title: 'Signing in · Vetogate Approvals',
  },
  {
    path: 'audit',
    component: AuditPage,
    canActivate: [authGuard],
    title: 'Audit log · Vetogate Approvals',
  },
  {
    path: '',
    component: ApprovalListPage,
    canActivate: [authGuard],
    children: [
      {
        path: '',
        pathMatch: 'full',
        component: NoSelection,
        title: 'Requests · Vetogate Approvals',
      },
      {
        path: ':id',
        component: ApprovalDetailPage,
        title: 'Request · Vetogate Approvals',
      },
    ],
  },
  {
    path: '**',
    redirectTo: '',
  },
];
