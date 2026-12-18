import { createCodeChallenge, createCodeVerifier, randomUrlSafe } from './pkce';

describe('pkce', () => {
  it('computes the expected S256 code challenge for a known verifier', async () => {
    const challenge = await createCodeChallenge('dBjftJeZ4CVP-mJ0kCcl1J2ZMtrzWd6v8tkZkoLnhh8');
    expect(challenge).toBe('lfK-FkB4O9csNAJU3pyymB5qg33zMoc9sIPXbuZeK8I');
  });

  it('creates a 43-character URL-safe code verifier without padding', () => {
    const verifier = createCodeVerifier();
    expect(verifier).toHaveLength(43);
    expect(verifier).toMatch(/^[A-Za-z0-9_-]{43}$/);
  });

  it('produces distinct verifiers on consecutive calls', () => {
    const first = createCodeVerifier();
    const second = createCodeVerifier();
    expect(first).not.toBe(second);
  });

  it('generates URL-safe unpadded random strings of the expected length', () => {
    const state = randomUrlSafe(16);
    expect(state).toHaveLength(22);
    expect(state).toMatch(/^[A-Za-z0-9_-]{22}$/);
  });
});
