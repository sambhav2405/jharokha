#!/usr/bin/env node
// Sambhav Gallery: offline vault decryptor.
// Usage:  node vault-decrypt.js <backup-folder> "<RECOVERY-KEY>" <output-folder>
// <backup-folder> is the "SambhavVaultBackup" folder that the app's "Export encrypted backup" puts in Downloads
// (it contains vault.hdr, index.bin and the data/ folder). Everything stays on your computer; no network is used.
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const [, , dir, rkey, out] = process.argv;
if (!dir || !rkey || !out) { console.log('Usage: node vault-decrypt.js <backup-folder> "<RECOVERY-KEY>" <output-folder>'); process.exit(1); }
const B32 = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const hmac = (k, d) => crypto.createHmac('sha256', k).update(d).digest();
function open(key, blob, aad) {                       // blob = ivLen | iv | ciphertext+tag
  const n = blob[0], iv = blob.subarray(1, 1 + n), body = blob.subarray(1 + n);
  const d = crypto.createDecipheriv('aes-256-gcm', key, iv); d.setAAD(Buffer.from(aad));
  d.setAuthTag(body.subarray(body.length - 16));
  return Buffer.concat([d.update(body.subarray(0, body.length - 16)), d.final()]);
}
function hkdf(ikm, salt, info, len) { return Buffer.from(crypto.hkdfSync('sha256', ikm, salt, info, len)); }
function streamDecrypt(ikm, data, aad) {              // Tink AES256_GCM_HKDF_1MB streaming format
  const SEG = 1 << 20, hl = data[0];
  const salt = data.subarray(1, 1 + 32), prefix = data.subarray(1 + 32, hl);
  const key = hkdf(ikm, salt, Buffer.from(aad), 32);
  const parts = []; let pos = hl, seg = 0;
  while (pos < data.length) {
    const size = seg === 0 ? SEG - hl : SEG;
    const end = Math.min(pos + size, data.length), last = end >= data.length;
    const nonce = Buffer.alloc(12); prefix.copy(nonce, 0); nonce.writeUInt32BE(seg, 7); nonce[11] = last ? 1 : 0;
    const body = data.subarray(pos, end);
    const d = crypto.createDecipheriv('aes-256-gcm', key, nonce); d.setAuthTag(body.subarray(body.length - 16));
    parts.push(d.update(body.subarray(0, body.length - 16)), d.final());
    pos = end; seg++;
  }
  return Buffer.concat(parts);
}
const pick = n => fs.existsSync(path.join(dir, n)) ? path.join(dir, n) : path.join(dir, n + '.new');
const hdr = JSON.parse(fs.readFileSync(pick('vault.hdr'), 'utf8'));
if (!hdr.wr) { console.error('This vault has no recovery key set.'); process.exit(2); }
const s = rkey.toUpperCase().split('').filter(c => B32.includes(c));
if (s.length !== 32) { console.error('The recovery key must have 32 letters/digits.'); process.exit(2); }
const raw = Buffer.alloc(20); let bits = 0, acc = 0, o = 0;
for (const c of s) { acc = ((acc << 5) | B32.indexOf(c)) & 0xffff; bits += 5; if (bits >= 8) { raw[o++] = (acc >> (bits - 8)) & 255; bits -= 8; } }
let mk;
try { mk = open(hmac(Buffer.from(hdr.rs, 'base64'), raw), Buffer.from(hdr.wr, 'base64'), 'sg-rec'); }
catch (e) { console.error('Wrong recovery key (or this backup was made before the key was changed).'); process.exit(3); }
const ikm = hmac(mk, 'file');
const index = JSON.parse(open(hmac(mk, 'index'), fs.readFileSync(pick('index.bin')), 'sg-index').toString());
fs.mkdirSync(out, { recursive: true });
let ok = 0;
for (const it of index) {
  try {
    const plain = streamDecrypt(ikm, fs.readFileSync(pick(path.join('data', it.id + '.bin'))), it.id);
    let name = it.n, k = 1; while (fs.existsSync(path.join(out, name))) name = it.n.replace(/(\.[^.]*)?$/, `_${k++}$1`);
    fs.writeFileSync(path.join(out, name), plain); ok++;
  } catch (e) { console.error('Could not decrypt', it.n, e.message); }
}
console.log(`Done: ${ok} of ${index.length} files decrypted into ${out}`);
