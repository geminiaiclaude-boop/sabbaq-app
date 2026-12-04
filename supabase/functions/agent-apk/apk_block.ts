// The agent's mark inside a signed APK (owner 2026-12-03: «حقن معرف الوكيل في ملف التنزيل»). An APK signed with v2/v3
// keeps its signatures in the APK Signing Block, just before the ZIP central directory; the verifier reads only its own
// IDs there and ignores any other pair, so one more pair (Sabbaq's ID, the agent's slug) leaves every signature valid.
// The block grows, so the end-of-central-directory record's offset of the central directory moves by the same amount.
// Pure functions over bytes: the function streams the APK's body untouched and sends only the rebuilt tail.

export const SABBAQ_AGENT_ID = 0x53425131; // "SBQ1"
const VERITY_PADDING_ID = 0x42726577;
const MAGIC = new TextEncoder().encode("APK Sig Block 42");
const EOCD_SIG = 0x06054b50;

export interface ApkTail {
  /** Where the APK Signing Block starts in the file. */
  blockStart: number;
  /** The central directory's offset and the file's length. */
  cdOffset: number;
  total: number;
}

/** The end-of-central-directory record: searched from the end (a ZIP comment is at most 65535 bytes). */
export function findEocd(tail: Uint8Array): number {
  const v = new DataView(tail.buffer, tail.byteOffset, tail.byteLength);
  for (let i = tail.byteLength - 22; i >= Math.max(0, tail.byteLength - 22 - 65535); i--) {
    if (v.getUint32(i, true) === EOCD_SIG && v.getUint16(i + 20, true) === tail.byteLength - 22 - i) return i;
  }
  throw new Error("no_eocd");
}

/** The central directory's offset, from the EOCD at [eocd] in [tail]. */
export function cdOffsetOf(tail: Uint8Array, eocd: number): number {
  return new DataView(tail.buffer, tail.byteOffset, tail.byteLength).getUint32(eocd + 16, true);
}

/** The signing block's whole length (its two size fields included), read from the 24 bytes before the central directory. */
export function blockLength(footer: Uint8Array): number {
  if (footer.byteLength !== 24) throw new Error("bad_footer");
  for (let i = 0; i < 16; i++) if (footer[8 + i] !== MAGIC[i]) throw new Error("no_signing_block");
  const size = Number(new DataView(footer.buffer, footer.byteOffset, 8).getBigUint64(0, true));
  if (size < 24 || size > 64 * 1024 * 1024) throw new Error("bad_block_size");
  return size + 8;
}

/** The pairs of a signing block given whole (from its first size field to its magic). */
export function readPairs(block: Uint8Array): Array<{ id: number; value: Uint8Array }> {
  const v = new DataView(block.buffer, block.byteOffset, block.byteLength);
  const end = block.byteLength - 24;
  const pairs: Array<{ id: number; value: Uint8Array }> = [];
  let at = 8;
  while (at < end) {
    if (at + 12 > end) throw new Error("bad_pair");
    const len = Number(v.getBigUint64(at, true));
    if (len < 4 || at + 8 + len > end) throw new Error("bad_pair");
    pairs.push({ id: v.getUint32(at + 8, true), value: block.subarray(at + 12, at + 8 + len) });
    at += 8 + len;
  }
  return pairs;
}

/**
 * The block again with Sabbaq's pair set to [value] (any earlier one replaced). A block padded to 4096 bytes (fs-verity)
 * is padded again to 4096, so the alignment the signer chose holds.
 */
export function rebuildBlock(block: Uint8Array, value: Uint8Array): Uint8Array {
  const pairs = readPairs(block);
  const padded = pairs.some((p) => p.id === VERITY_PADDING_ID);
  const kept = pairs.filter((p) => p.id !== SABBAQ_AGENT_ID && p.id !== VERITY_PADDING_ID);
  kept.push({ id: SABBAQ_AGENT_ID, value });
  let pairsLen = kept.reduce((n, p) => n + 12 + p.value.byteLength, 0);
  if (padded) {
    // The whole block (8 + pairs + 8 + 16) a multiple of 4096, with a padding pair of at least its 12-byte header.
    const without = 8 + pairsLen + 24;
    const pad = (4096 - ((without + 12) % 4096)) % 4096;
    kept.push({ id: VERITY_PADDING_ID, value: new Uint8Array(pad) });
    pairsLen += 12 + pad;
  }
  const size = pairsLen + 24;
  const out = new Uint8Array(size + 8);
  const v = new DataView(out.buffer);
  v.setBigUint64(0, BigInt(size), true);
  let at = 8;
  for (const p of kept) {
    v.setBigUint64(at, BigInt(p.value.byteLength + 4), true);
    v.setUint32(at + 8, p.id, true);
    out.set(p.value, at + 12);
    at += 12 + p.value.byteLength;
  }
  v.setBigUint64(at, BigInt(size), true);
  out.set(MAGIC, at + 8);
  return out;
}

/** The EOCD record copied with its central-directory offset moved by [delta]. */
export function shiftEocd(eocdRecord: Uint8Array, delta: number): Uint8Array {
  const out = eocdRecord.slice();
  const v = new DataView(out.buffer);
  const offset = v.getUint32(16, true) + delta;
  if (offset < 0 || offset > 0xffffffff) throw new Error("bad_offset");
  v.setUint32(16, offset, true);
  return out;
}

/** The agent's value as the app reads it: «agent=<slug>». */
export function agentValue(slug: string): Uint8Array {
  if (!/^[2-9a-hjkmnp-z]{8}$/.test(slug)) throw new Error("bad_slug");
  return new TextEncoder().encode(`agent=${slug}`);
}

/**
 * The whole marked file from the original's bytes (tests and small files): body, new block, central directory, EOCD.
 * The function does the same in parts, streaming the body.
 */
export function markApk(apk: Uint8Array, slug: string): Uint8Array {
  const eocd = findEocd(apk);
  const cd = cdOffsetOf(apk, eocd);
  const blockLen = blockLength(apk.subarray(cd - 24, cd));
  const start = cd - blockLen;
  const block = rebuildBlock(apk.subarray(start, cd), agentValue(slug));
  const delta = block.byteLength - blockLen;
  const tailCd = apk.subarray(cd, eocd);
  const newEocd = shiftEocd(apk.subarray(eocd), delta);
  const out = new Uint8Array(start + block.byteLength + tailCd.byteLength + newEocd.byteLength);
  out.set(apk.subarray(0, start), 0);
  out.set(block, start);
  out.set(tailCd, start + block.byteLength);
  out.set(newEocd, start + block.byteLength + tailCd.byteLength);
  return out;
}

/** The agent's slug in a marked APK, or null (what the app does on its own file). */
export function readAgent(apk: Uint8Array): string | null {
  try {
    const eocd = findEocd(apk);
    const cd = cdOffsetOf(apk, eocd);
    const len = blockLength(apk.subarray(cd - 24, cd));
    const pair = readPairs(apk.subarray(cd - len, cd)).find((p) => p.id === SABBAQ_AGENT_ID);
    const text = pair ? new TextDecoder().decode(pair.value) : "";
    return /^agent=[2-9a-hjkmnp-z]{8}$/.test(text) ? text.slice(6) : null;
  } catch {
    return null;
  }
}
