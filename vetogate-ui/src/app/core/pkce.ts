function getWebCrypto(): Crypto {
  const cryptoApi = globalThis.crypto;
  if (!cryptoApi || typeof cryptoApi.getRandomValues !== 'function') {
    throw new Error('Web Crypto API is not available in this browser context.');
  }
  return cryptoApi;
}

function encodeBase64Url(bytes: Uint8Array): string {
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function randomUrlSafe(byteLength: number): string {
  if (!Number.isInteger(byteLength) || byteLength < 0) {
    throw new RangeError('byteLength must be a non-negative integer.');
  }
  const cryptoApi = getWebCrypto();
  const bytes = new Uint8Array(byteLength);
  if (byteLength > 0) {
    cryptoApi.getRandomValues(bytes);
  }
  return encodeBase64Url(bytes);
}

export function createCodeVerifier(): string {
  return randomUrlSafe(32);
}

export async function createCodeChallenge(verifier: string): Promise<string> {
  const cryptoApi = getWebCrypto();
  if (!cryptoApi.subtle || typeof cryptoApi.subtle.digest !== 'function') {
    throw new Error('Web Crypto SubtleCrypto API is not available in this browser context.');
  }
  const encoded = new TextEncoder().encode(verifier);
  const digest = await cryptoApi.subtle.digest('SHA-256', encoded);
  return encodeBase64Url(new Uint8Array(digest));
}
