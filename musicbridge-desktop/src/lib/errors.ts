import {
  describeUserError,
  errorCodeOf,
  isRetryableError,
  shouldShowRetry as policyShouldShowRetry
} from '../../electron/error-policy';

export interface AnyError {
  kind?: string;
  code?: string;
  message: string;
  retryable?: boolean;
}

export function formatErrorText(error: AnyError | null | undefined, prefix?: string): string {
  return describeUserError(error, prefix);
}

export function isRetryable(error: AnyError | null | undefined): boolean {
  return isRetryableError(error);
}

export function shouldShowRetry(error: AnyError | null | undefined, hasHandler: boolean): boolean {
  return policyShouldShowRetry(error, hasHandler);
}

export function codeOf(error: AnyError | null | undefined): string {
  return errorCodeOf(error);
}
