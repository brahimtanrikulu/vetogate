import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { AuthService, sanitizeReturnUrl } from './auth.service';

export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);

  if (auth.getValidToken() !== null) {
    return true;
  }

  const returnUrl = sanitizeReturnUrl(state.url);
  return router.createUrlTree(['/login'], {
    queryParams: { returnUrl },
  });
};
