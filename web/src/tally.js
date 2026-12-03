// Zähler einer Schicht – Pannen und Mitgliedschaften, jeweils mit frei wählbaren Unterkategorien,
// dazu SEPA-Lastschriften – und die Einstellungen, welche Unterkategorien jemand zählt.
// Reine Regeln ohne Browser und ohne Firebase, damit sie testbar sind. Dieselben Regeln wie in
// der Android-App (core/Tally.kt); die Schlüssel stehen so auch in database.rules.json.
//
// Aufbau eines Zählerstands:
//   pannen            Pannen insgesamt (wie bisher)
//   pannenDetail      davon je Unterkategorie: { weiterfahrt: 2, … } (nur Werte ab 1)
//   mitglieder        Mitgliedschaften insgesamt
//   mitgliederDetail  davon je Unterkategorie
//   sepa              SEPA-Lastschriften – eigene Zahl, NICHT Teil der Mitgliedschaften
// Die Summe einer Unterteilung ist nie größer als die Gesamtzahl; der Rest wurde ohne
// Unterkategorie gezählt (zum Beispiel bevor Unterkategorien eingeschaltet wurden).

export const COUNT_MAX = 999;

export const PANNEN_ARTEN = [
  { key: 'weiterfahrt', label: 'Weiterfahrt möglich' },
  { key: 'weiterfahrtBeschraenkt', label: 'Weiterfahrt beschränkt möglich' },
  { key: 'keineAktion', label: 'Keine weiteren Aktionen' },
  { key: 'selbstGeschleppt', label: 'Selbst geschleppt' },
  { key: 'fehlfahrt', label: 'Fehlfahrt' },
  { key: 'abschleppenPhz', label: 'Abschleppen über PHZ' },
  { key: 'blSchutzbrief', label: 'B&L Schutzbrief' },
  { key: 'batterien', label: 'Batterien' },
];

export const MITGLIEDER_ARTEN = [
  { key: 'kind', label: 'Kind' },
  { key: 'basisEinzel', label: 'Basis Einzel' },
  { key: 'basisPartner', label: 'Basis Partner' },
  { key: 'plusEinzel', label: 'Plus Einzel' },
  { key: 'plusPartner', label: 'Plus Partner' },
  { key: 'premiumEinzel', label: 'Premium Einzel' },
  { key: 'premiumPartner', label: 'Premium Partner' },
  { key: 'upgradePlus', label: 'Upgrade auf Plus' },
  { key: 'upgradePremium', label: 'Upgrade auf Premium' },
];

export const SEPA_LABEL = 'SEPA-Lastschrift';
export const OHNE_LABEL = 'Ohne Unterkategorie';

/** Die beiden Bereiche mit Gesamtzahl und Unterteilung. */
export const AREAS = {
  pannen: { total: 'pannen', detail: 'pannenDetail', arten: PANNEN_ARTEN, title: 'Pannen', today: 'Pannen heute' },
  mitglieder: { total: 'mitglieder', detail: 'mitgliederDetail', arten: MITGLIEDER_ARTEN, title: 'Mitgliedschaften', today: 'Mitgliedschaften heute' },
};

const isCount = (n, min = 0) => Number.isInteger(n) && n >= min && n <= COUNT_MAX;

export function emptyTally() {
  return { pannen: 0, pannenDetail: {}, mitglieder: 0, mitgliederDetail: {}, sepa: 0 };
}

function cleanDetail(value, arten) {
  const out = {};
  if (!value || typeof value !== 'object') return out;
  for (const { key } of arten) if (isCount(value[key], 1)) out[key] = value[key];
  return out;
}

export function detailSum(detail) {
  return Object.values(detail || {}).reduce((sum, n) => sum + n, 0);
}

/**
 * Zählerstand aus einem beliebigen Eintrag (laufender Dienst, Schicht der Historie, Antwort des
 * Servers): Fehlendes zählt als 0, Unbekanntes fällt weg. Ist eine Unterteilung größer als ihre
 * Gesamtzahl, gilt die Unterteilung.
 */
export function readTally(value) {
  const v = value && typeof value === 'object' ? value : {};
  const out = emptyTally();
  for (const area of Object.values(AREAS)) {
    const detail = cleanDetail(v[area.detail], area.arten);
    const total = isCount(v[area.total]) ? v[area.total] : 0;
    out[area.detail] = detail;
    out[area.total] = Math.min(COUNT_MAX, Math.max(total, detailSum(detail)));
  }
  out.sepa = isCount(v.sepa) ? v.sepa : 0;
  return out;
}

/** Was davon in der Datenbank steht: Pannen immer, alles andere nur, wenn es etwas zu zählen gab. */
export function cloudTally(value) {
  const t = readTally(value);
  const out = { pannen: t.pannen };
  if (Object.keys(t.pannenDetail).length) out.pannenDetail = { ...t.pannenDetail };
  if (t.mitglieder > 0) out.mitglieder = t.mitglieder;
  if (Object.keys(t.mitgliederDetail).length) out.mitgliederDetail = { ...t.mitgliederDetail };
  if (t.sepa > 0) out.sepa = t.sepa;
  return out;
}

export function sameTally(a, b) {
  return JSON.stringify(cloudTally(a)) === JSON.stringify(cloudTally(b));
}

/** Wie viele der Gesamtzahl ohne Unterkategorie gezählt wurden. */
export function uncategorized(value, area) {
  const t = readTally(value);
  return t[AREAS[area].total] - detailSum(t[AREAS[area].detail]);
}

/**
 * Ändert einen Zähler um +1 oder −1. `area` = 'pannen' | 'mitglieder' | 'sepa'; `key` = eine
 * Unterkategorie oder null (Gesamtzahl ohne Unterkategorie). Liefert den neuen Stand oder null,
 * wenn sich nichts ändert (Grenze erreicht).
 *  - Unterkategorie +1 zählt auch in die Gesamtzahl, −1 nimmt dort wieder eins weg.
 *  - Ohne Unterkategorie −1 nimmt zuerst von dem, was ohne Unterkategorie gezählt wurde; ist da
 *    nichts mehr, von der letzten Unterkategorie, in der etwas steht – die Summe bleibt stimmig.
 */
export function changeTally(value, area, key, delta) {
  const t = readTally(value);
  if (area === 'sepa') {
    const next = Math.min(COUNT_MAX, Math.max(0, t.sepa + delta));
    return next === t.sepa ? null : { ...t, sepa: next };
  }
  const a = AREAS[area];
  if (!a || (delta !== 1 && delta !== -1)) return null;
  const detail = { ...t[a.detail] };
  let total = t[a.total];
  if (key !== null && key !== undefined) {
    if (!a.arten.some((art) => art.key === key)) return null;
    if (delta > 0) {
      if (total >= COUNT_MAX) return null;
      detail[key] = (detail[key] || 0) + 1;
      total += 1;
    } else {
      if (!detail[key]) return null;
      detail[key] -= 1;
      if (detail[key] === 0) delete detail[key];
      total -= 1;
    }
  } else if (delta > 0) {
    if (total >= COUNT_MAX) return null;
    total += 1;
  } else {
    if (total <= 0) return null;
    if (total - detailSum(detail) <= 0) {
      const last = [...a.arten].reverse().find((art) => detail[art.key] > 0);
      detail[last.key] -= 1;
      if (detail[last.key] === 0) delete detail[last.key];
    }
    total -= 1;
  }
  return { ...t, [a.total]: total, [a.detail]: detail };
}

// ------------------------------------------------------------------ Einstellungen

export function emptyCategories() {
  return { pannen: [], mitglieder: [], sepa: false };
}

function cleanKeys(value, arten) {
  if (Array.isArray(value)) return arten.map((art) => art.key).filter((key) => value.includes(key));
  if (value && typeof value === 'object') return arten.map((art) => art.key).filter((key) => value[key] === true);
  return [];
}

/** Einstellungen aus dem Speicher des Geräts (Listen) oder aus der Datenbank ({ key: true }). */
export function readCategories(value) {
  const v = value && typeof value === 'object' ? value : {};
  return {
    pannen: cleanKeys(v.pannen, PANNEN_ARTEN),
    mitglieder: cleanKeys(v.mitglieder, MITGLIEDER_ARTEN),
    sepa: v.sepa === true,
  };
}

export function sameCategories(a, b) {
  return JSON.stringify(readCategories(a)) === JSON.stringify(readCategories(b));
}

/** So stehen die Einstellungen unter /settings/<uid>. */
export function cloudCategories(value, updatedAt) {
  const c = readCategories(value);
  const out = {};
  if (c.pannen.length) out.pannen = Object.fromEntries(c.pannen.map((key) => [key, true]));
  if (c.mitglieder.length) out.mitglieder = Object.fromEntries(c.mitglieder.map((key) => [key, true]));
  if (c.sepa) out.sepa = true;
  out.updatedAt = updatedAt;
  return out;
}

/**
 * Wird in diesem Bereich nach Unterkategorien gezählt? Dann zeigt die Übersicht nur die Summe,
 * und ein Tipp darauf öffnet die Aufschlüsselung. (Bei Mitgliedschaften zählt auch SEPA mit.)
 */
export function detailMode(categories, area) {
  const c = readCategories(categories);
  return area === 'pannen' ? c.pannen.length > 0 : c.mitglieder.length > 0 || c.sepa;
}

/**
 * Zeilen der Aufschlüsselung: eingeschaltete Unterkategorien (und ausgeschaltete, in denen noch
 * etwas steht), „Ohne Unterkategorie“ (wenn dort etwas steht – oder wenn sonst nichts zu zählen
 * wäre) und bei Mitgliedschaften SEPA. `kind` = 'art' | 'ohne' | 'sepa'.
 */
export function detailRows(value, categories, area) {
  const t = readTally(value);
  const c = readCategories(categories);
  const a = AREAS[area];
  const on = new Set(c[area]);
  const rows = [];
  for (const art of a.arten) {
    const count = t[a.detail][art.key] || 0;
    if (on.has(art.key) || count > 0) rows.push({ kind: 'art', key: art.key, label: art.label, value: count, off: !on.has(art.key) });
  }
  const rest = t[a.total] - detailSum(t[a.detail]);
  if (rest > 0 || on.size === 0) rows.push({ kind: 'ohne', key: null, label: OHNE_LABEL, value: rest, off: false });
  if (area === 'mitglieder' && (c.sepa || t.sepa > 0)) rows.push({ kind: 'sepa', key: null, label: SEPA_LABEL, value: t.sepa, off: !c.sepa });
  return rows;
}
