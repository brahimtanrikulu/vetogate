import { HttpErrorResponse } from '@angular/common/http';
import { ProblemDetail } from './models';

export interface ParsedApiError {
  readonly status: number | null;
  readonly title: string;
  readonly detail: string;
  readonly isSeparationOfDuties: boolean;
  readonly isForbidden: boolean;
  readonly isConflict: boolean;
  readonly isNotFound: boolean;
}

const SEPARATION_OF_DUTIES_TITLE_TR = 'görevler ayrılığı ihlali';
const SEPARATION_OF_DUTIES_TITLE_EN = 'separation of duties';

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
  const trLower = problem.title.toLocaleLowerCase('tr-TR');
  const enLower = problem.title.toLocaleLowerCase('en-US');
  return (
    trLower.includes(SEPARATION_OF_DUTIES_TITLE_TR) ||
    enLower.includes(SEPARATION_OF_DUTIES_TITLE_EN)
  );
}

export function parseApiError(error: unknown, fallbackMessage: string): ParsedApiError {
  if (!(error instanceof HttpErrorResponse)) {
    return {
      status: null,
      title: 'Unexpected error',
      detail: fallbackMessage,
      isSeparationOfDuties: false,
      isForbidden: false,
      isConflict: false,
      isNotFound: false,
    };
  }

  const status = error.status;
  const problem = extractProblemDetail(error.error);

  if (status === 0) {
    return {
      status: 0,
      title: 'Connection error',
      detail: 'Unable to reach the server. Check your network connection.',
      isSeparationOfDuties: false,
      isForbidden: false,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (isSeparationOfDutiesProblem(status, problem)) {
    return {
      status: 403,
      title: 'You cannot approve your own request',
      detail:
        problem?.detail ??
        'Due to separation of duties, you cannot approve or reject a request initiated on your behalf.',
      isSeparationOfDuties: true,
      isForbidden: true,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (status === 403) {
    return {
      status: 403,
      title: problem?.title ?? 'Access denied',
      detail: problem?.detail ?? 'You do not have permission for this action.',
      isSeparationOfDuties: false,
      isForbidden: true,
      isConflict: false,
      isNotFound: false,
    };
  }

  if (status === 404) {
    return {
      status: 404,
      title: problem?.title ?? 'Record not found',
      detail: problem?.detail ?? 'The requested record was not found or you do not have access.',
      isSeparationOfDuties: false,
      isForbidden: false,
      isConflict: false,
      isNotFound: true,
    };
  }

  if (status === 409) {
    return {
      status: 409,
      title: problem?.title ?? 'Approval status changed',
      detail:
        problem?.detail ??
        'This record is no longer pending; someone else may have decided or it may have expired.',
      isSeparationOfDuties: false,
      isForbidden: false,
      isConflict: true,
      isNotFound: false,
    };
  }

  return {
    status,
    title: problem?.title ?? 'Request failed',
    detail: problem?.detail ?? fallbackMessage,
    isSeparationOfDuties: false,
    isForbidden: false,
    isConflict: false,
    isNotFound: false,
  };
}
