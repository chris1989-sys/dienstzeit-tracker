import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  newRequest, randomToken, authorizationUrl, parseRedirect, looksLikeRedirect, claims, checkIdToken,
  PERSONAL_CLAIMS,
} from '../src/oauth.js';

const CLIENT = '1234-abc.apps.googleusercontent.com';
const b64 = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');
const token = (payload) => b64({ alg: 'RS256' }) + '.' + b64(payload) + '.unterschrift';
const NOW = 1_800_000_000_000;
const good = (extra = {}) => ({
  iss: 'https://accounts.google.com', aud: CLIENT, azp: CLIENT, sub: '100000000000000000001',
  nonce: 'n-1', iat: NOW / 1000 - 10, exp: NOW / 1000 + 3600, ...extra,
});

test('Erkennungszeichen sind zufällig und lang genug', () => {
  const a = newRequest();
  const b = newRequest();
  assert.match(a.state, /^[A-Za-z0-9_-]{22}$/);
  assert.match(a.nonce, /^[A-Za-z0-9_-]{22}$/);
  assert.notEqual(a.state, b.state);
  assert.notEqual(a.state, a.nonce);
  assert.match(randomToken(32), /^[A-Za-z0-9_-]{43}$/);
});

test('Die Anfrage an Google verlangt nur „openid“ – keine E-Mail, kein Profil', () => {
  const url = new URL(authorizationUrl('https://accounts.google.com/o/oauth2/v2/auth', CLIENT,
    'https://example.web.app/__/auth/handler', { state: 's-1', nonce: 'n-1' }));
  const params = Object.fromEntries(url.searchParams);
  assert.deepEqual(params, {
    client_id: CLIENT,
    redirect_uri: 'https://example.web.app/__/auth/handler',
    response_type: 'id_token',
    scope: 'openid',
    state: 's-1',
    nonce: 'n-1',
    prompt: 'select_account',
  });
});

test('Rücksprung: nur mit dem eigenen Erkennungszeichen', () => {
  assert.deepEqual(parseRedirect('#state=s-1&id_token=abc.def.ghi&authuser=0', '', 's-1'), { kind: 'token', idToken: 'abc.def.ghi' });
  assert.deepEqual(parseRedirect('#state=fremd&id_token=abc', '', 's-1'), { kind: 'foreign' });
  assert.deepEqual(parseRedirect('#id_token=abc', '', 's-1'), { kind: 'foreign' });
  assert.deepEqual(parseRedirect('', '', 's-1'), { kind: 'foreign' });
  assert.deepEqual(parseRedirect('#state=s-1&id_token=abc', '', null), { kind: 'foreign' });
  assert.deepEqual(parseRedirect('#state=s-1&error=access_denied', '', 's-1'), { kind: 'denied', error: 'access_denied' });
  assert.deepEqual(parseRedirect('', '?state=s-1&error=access_denied', 's-1'), { kind: 'denied', error: 'access_denied' });
  assert.deepEqual(parseRedirect('#state=s-1', '', 's-1'), { kind: 'denied', error: 'kein Token' });
  assert.equal(parseRedirect('#state=s-1&error=' + 'x'.repeat(200), '', 's-1').error.length, 60);
});

test('Adresse sieht nach einem Rücksprung aus', () => {
  assert.equal(looksLikeRedirect('#state=a&id_token=b', ''), true);
  assert.equal(looksLikeRedirect('', '?error=access_denied&state=a'), true);
  assert.equal(looksLikeRedirect('#freunde', ''), false);
  assert.equal(looksLikeRedirect('', ''), false);
});

test('Token lesen', () => {
  assert.equal(claims('kein token'), null);
  assert.equal(claims('a.b'), null);
  assert.equal(claims('a.!!!.c'), null);
  assert.equal(claims('a.' + Buffer.from('[1]').toString('base64url') + '.c'), null);
  assert.equal(claims(token({ sub: 'x', name: 'Jörg' })).name, 'Jörg');
});

test('Token-Prüfung: nur die Kennnummer darf drinstehen', () => {
  assert.deepEqual(checkIdToken(token(good()), CLIENT, 'n-1', NOW), { kind: 'ok', subject: '100000000000000000001' });
  // at_hash, azp, iat, exp, jti … sind technische Angaben, keine zur Person.
  assert.equal(checkIdToken(token(good({ at_hash: 'x', jti: 'y' })), CLIENT, 'n-1', NOW).kind, 'ok');
  for (const name of PERSONAL_CLAIMS) {
    const result = checkIdToken(token(good({ [name]: 'wert' })), CLIENT, 'n-1', NOW);
    assert.deepEqual(result, { kind: 'personal', subject: '100000000000000000001', personal: [name] }, name);
  }
  assert.deepEqual(checkIdToken(token(good({ email: 'a@b.c', picture: 'p' })), CLIENT, 'n-1', NOW).personal, ['email', 'picture']);
});

test('Token-Prüfung: fremde, falsche und abgelaufene Tokens werden verworfen', () => {
  const bad = (payload, nonce = 'n-1') => checkIdToken(token(payload), CLIENT, nonce, NOW);
  assert.equal(checkIdToken('unsinn', CLIENT, 'n-1', NOW).reason, 'Token unlesbar');
  assert.equal(bad(good({ iss: 'https://boese.example' })).reason, 'Token nicht von Google');
  assert.equal(bad(good({ aud: 'andere-app' })).reason, 'Token für andere App');
  assert.equal(bad(good({ nonce: 'anders' })).reason, 'Token passt nicht zur Anmeldung');
  assert.equal(bad(good({ nonce: undefined })).reason, 'Token passt nicht zur Anmeldung');
  assert.equal(bad(good(), null).reason, 'Token passt nicht zur Anmeldung');
  assert.equal(bad(good({ exp: NOW / 1000 - 3600 })).reason, 'Token abgelaufen');
  assert.equal(bad(good({ sub: '' })).reason, 'Token ohne Kennnummer');
  assert.equal(bad(good({ sub: 12345 })).reason, 'Token ohne Kennnummer');
});
