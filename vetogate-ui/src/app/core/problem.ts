import { HttpErrorResponse } from '@angular/common/http';
import { ProblemDetail } from './models';

export interface ParsedApiError {
  readonly status: number | null;
  readonly title: string;
  readonly detail: string;
  readonly isSeparationOfDuties: boolean;
  readonly isConflict: boolean;
  readonly isNotFound: boolean;
}

const SEPARATION_OF_DUTIES_TITLE = 'Görevler ayrılığı ihlali';

export function extractProblemDetail(body: unknown): ProblemDetail | null {
  let candidate: unknown = body;
  if (typeof candidate === 'string') {
    const trimmed = candidate.trim();
    if (!trimmed.startsWith('{')) {
      return null;
    }
    try {
      candidate = JSON.parse(trimmed) as unknown;
    } catch {
      return null;
    }
  }
  if (candidate === null || typeof candidate !== 'object' || Array.isArray(candidate)) {
    return null;
  }
  const record = candidate as Record<string, unknown>;
  const title = typeof record['title'] === 'string' ? record['title'] : undefined;
  const detail = typeof record['detail'] === 'string' ? record['detail'] : undefined;
  const status = typeof record['status'] === 'number' ? record['status'] : undefined;
  if (title === undefined && detail === undefined && status === undefined) {
    return null;
  }
  return { title, detail, status };
}

export function isSeparationOfDutiesProblem(
  status: number | null,
  problem: ProblemDetail | null,
): boolean {
  if (status !== 403 || !problem?.title) {
    return false;
  }
  return problem.title.toLocaleLowerCase('tr-TR').includes(
    SEPARATION_OF_DUTIES_TITLE.toLocaleLowerCase('tr-TR'),
  );
}

export function parseApiError(error: unknown, fallbackMessage: string): ParsedApiError {
  if (!(error instanceof HttpErrorResponse)) {
    return {
      status: null,
      title: 'Beklenmeyen hata',
      detail: fallbackMessage,
      isSeparationOfDuties: false,
      isConflict: false,
      isNotFound: false,
    };
  }

  const status = error.status;
  const problem = extractProblemDetail(error.error);

  if (status === 0) {
    return {
      status: 0,
      title: 'Bağlantı hatası',
      detail: 'Sunucuya ulaşılamıyor. Ağ bağlantınızı kontrol edin.',
      isSeparationOfDuties: false,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (isSeparationOfDutiesProblem(status, problem)) {
    return {
      status: 403,
      title: 'Kendi isteğinizi onaylayamazsınız',
      detail: problem?.detail ?? 'Görevler ayrılığı gereği kendi başlattığınız isteği onaylayamaz veya reddedemezsiniz.',
      isSeparationOfDuties: true,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (status === 403) {
    return {
      status: 403,
      title: problem?.title ?? 'Yetkisiz işlem',
      detail: problem?.detail ?? 'Bu işlem için vetogate:approve yetkisi gereklidir.',
      isSeparationOfDuties: false,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (status === 404) {
    return {
      status: 404,
      title: 'Onay kaydı bulunamadı',
      detail: problem?.detail ?? 'Onay kaydı bulunamadı veya erişiminiz yok.',
      isSeparationOfDuties: false,
      isConflict: false,
      isNotFound: true,
    };
  }

  if (status === 409) {
    return {
      status: 409,
      title: problem?.title ?? 'Onay durumu değişti',
      detail: problem?.detail ?? 'Bu kayıt artık beklemede değil; başka bir kişi karar vermiş veya süresi dolmuş olabilir.',
      isSeparationOfDuties: false,
      isConflict: true,
      isNotFound: false,
    };
  }

  return {
    status,
    title: problem?.title ?? 'İşlem başarısız',
    detail: problem?.detail ?? fallbackMessage,
    isSeparationOfDuties: false,
    isConflict: false,
    isNotFound: false,
  };
}
