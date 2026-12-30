// Domain errors. The HTTP adapter maps them to status codes; the message never reaches the client.
export type ErrorCode =
  | 'BAD_REQUEST' | 'UNAUTHORIZED' | 'FORBIDDEN' | 'PENDING' | 'NOT_FOUND' | 'CONFLICT'
  | 'TOO_LARGE' | 'QUOTA' | 'RATE_LIMITED' | 'UNSUPPORTED_MEDIA';

export class DomainError extends Error {
  constructor(readonly code: ErrorCode, message: string = code, readonly retryAfterS?: number) {
    super(message);
    this.name = 'DomainError';
  }
}

export const fail = (code: ErrorCode, message?: string, retryAfterS?: number): never => {
  throw new DomainError(code, message, retryAfterS);
};
