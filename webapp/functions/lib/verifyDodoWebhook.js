const { createHmac, timingSafeEqual } = require('node:crypto');

function hasDodoWebhookEnvelope({ headers, rawBody }) {
  const id = headers['webhook-id'];
  const timestamp = headers['webhook-timestamp'];
  const signature = headers['webhook-signature'];
  return Buffer.isBuffer(rawBody) && rawBody.length > 0
    && typeof id === 'string' && id.trim() !== ''
    && typeof signature === 'string' && signature.trim() !== ''
    && typeof timestamp === 'string' && /^\d+$/.test(timestamp)
    && Math.abs(Math.floor(Date.now() / 1000) - Number(timestamp)) <= 300;
}

function verifyDodoWebhook(request, secret) {
  if (!hasDodoWebhookEnvelope(request) || typeof secret !== 'string') return false;
  const encodedKey = secret.replace(/^whsec_/, '');
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encodedKey)) return false;
  const key = Buffer.from(encodedKey, 'base64');
  if (key.length === 0 || key.toString('base64').replace(/=+$/, '') !== encodedKey.replace(/=+$/, '')) return false;

  const { headers, rawBody } = request;
  const expected = Buffer.from(createHmac('sha256', key)
    .update(`${headers['webhook-id']}.${headers['webhook-timestamp']}.`)
    .update(rawBody)
    .digest('base64'));
  return headers['webhook-signature'].split(' ').some(signature => {
    if (!signature.startsWith('v1,')) return false;
    const actual = Buffer.from(signature.slice(3));
    return actual.length === expected.length && timingSafeEqual(actual, expected);
  });
}

module.exports = { hasDodoWebhookEnvelope, verifyDodoWebhook };
