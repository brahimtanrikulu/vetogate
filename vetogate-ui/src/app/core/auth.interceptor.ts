import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService, sanitizeReturnUrl } from './auth.service';

const PUBLIC_API_PATHS = new Set(['/api/ui/config', '/api/dev/token']);

function resolveSameOriginApiPath(requestUrl: string): string | null {
  const rawOrigin = globalThis.location?.origin;
  const baseOrigin =
    rawOrigin && rawOrigin !== 'null' && (rawOrigin.startsWith('http://') || rawOrigin.startsWith('https://'))
      ? rawOrigin
      : 'http://vetogate.local';
  try {
    const resolved = new URL(requestUrl, baseOrigin);
    if (resolved.origin !== baseOrigin) {
      return null;
    }
    if (resolved.pathname === '/api' || resolved.pathname.startsWith('/api/')) {
      return resolved.pathname;
    }
    return null;
  } catch {
    return null;
  }
}

export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const apiPath = resolveSameOriginApiPath(req.url);

  let outgoing = req;
  if (apiPath !== null && !PUBLIC_API_PATHS.has(apiPath) && !req.headers.has('Authorization')) {
    const token = auth.getValidToken();
    if (token !== null) {
      outgoing = req.clone({
        setHeaders: {
          Authorization: `Bearer ${token}`,
        },
      });
    }
  }

  return next(outgoing).pipe(
    catchError((error: unknown) => {
      if (
        error instanceof HttpErrorResponse &&
        error.status === 401 &&
        apiPath !== null &&
        !PUBLIC_API_PATHS.has(apiPath)
      ) {
        auth.logout();
        if (!router.url.startsWith('/login')) {
          const returnUrl = sanitizeReturnUrl(router.url);
          void router.navigate(['/login'], {
            queryParams: { returnUrl },
          });
        }
      }
      return throwError(() => error);
    }),
  );
};
