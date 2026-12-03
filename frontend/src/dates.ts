/** Datum und Uhrzeit im gewählten Format. Der Administrator setzt den Standard, jeder Benutzer kann ihn für sich ändern
 *  (Einstellungen › Darstellung); «Automatisch» folgt dem Browser. Jede Datumsausgabe der Oberfläche läuft hierüber,
 *  und die Reihenfolge geht im Header X-ABW-Date mit, damit auch Meldungen des Servers passen. */
import { uiLang } from './i18n'

export type DateOrder = 'dmy' | 'mdy' | 'ymd'
export type DateFormat = 'auto' | DateOrder
export type TimeFormat = 'auto' | '24' | '12'
export const DATE_FORMATS: DateFormat[] = ['auto', 'dmy', 'mdy', 'ymd']
export const TIME_FORMATS: TimeFormat[] = ['auto', '24', '12']

const KEY = 'abw-date-format'
let fmt: { date: DateFormat; time: TimeFormat } = { date: 'auto', time: 'auto' }
try {
  const v = JSON.parse(localStorage.getItem(KEY) ?? 'null')
  if (DATE_FORMATS.includes(v?.date) && TIME_FORMATS.includes(v?.time)) fmt = v
} catch { /* privat: Standard */ }

/** Wirksames Format setzen (aus /api/auth/state). Liefert true, wenn es sich geändert hat. */
export function setDateTimeFormat(date: string | null | undefined, time: string | null | undefined): boolean {
  const next = { date: DATE_FORMATS.includes(date as DateFormat) ? date as DateFormat : 'auto', time: TIME_FORMATS.includes(time as TimeFormat) ? time as TimeFormat : 'auto' }
  if (next.date === fmt.date && next.time === fmt.time) return false
  fmt = next
  try { localStorage.setItem(KEY, JSON.stringify(fmt)) } catch { /* privat */ }
  return true
}

const browser = () => navigator.languages?.[0] ?? navigator.language ?? 'en-GB'

/** Reihenfolge, wie der Browser sie schreibt (en-US: Monat zuerst, sv/ISO: Jahr zuerst) */
function browserOrder(): DateOrder {
  try {
    const parts = new Intl.DateTimeFormat(browser(), { day: '2-digit', month: '2-digit', year: 'numeric' }).formatToParts(new Date(2027, 1, 3))
    const first = parts.find(p => p.type === 'day' || p.type === 'month' || p.type === 'year')?.type
    return first === 'year' ? 'ymd' : first === 'month' ? 'mdy' : 'dmy'
  } catch { return 'dmy' }
}

export const dateOrder = (): DateOrder => fmt.date === 'auto' ? browserOrder() : fmt.date

export const hour12 = (): boolean => {
  if (fmt.time !== 'auto') return fmt.time === '12'
  try { return new Intl.DateTimeFormat(browser(), { hour: 'numeric' }).resolvedOptions().hour12 ?? false } catch { return false }
}

/** Sprache für Monats- und Wochentagsnamen; auf Englisch passt die Region zur Reihenfolge («Feb 3» oder «3 Feb»). */
export const dateLocale = (): string => uiLang() === 'de' ? 'de-CH' : uiLang() === 'fr' ? 'fr-FR' : dateOrder() === 'mdy' ? 'en-US' : 'en-GB'

const asDate = (d: Date | string | number) => {
  if (d instanceof Date) return d
  return typeof d === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(d) ? new Date(d + 'T12:00:00') : new Date(d)  // reiner Tag: Mittag, keine Zeitzonenverschiebung
}

/** Datum als Zahlen: 03.02.2027, 03/02/2027, 02/03/2027 oder 2027-02-03. Ohne Jahr: 3.2., 3/2, 2/3 oder 02-03. */
export function numDate(value: Date | string | number, opts: { year?: boolean; order?: DateOrder } = {}): string {
  const d = asDate(value)
  const year = opts.year ?? true
  const o = opts.order ?? dateOrder()
  const dd = d.getDate(), mm = d.getMonth() + 1, pad = (n: number) => String(n).padStart(2, '0')
  if (o === 'ymd') return year ? `${d.getFullYear()}-${pad(mm)}-${pad(dd)}` : `${pad(mm)}-${pad(dd)}`
  const [a, b] = o === 'mdy' ? [mm, dd] : [dd, mm]
  const dots = uiLang() === 'de' && o === 'dmy'
  if (!year) return dots ? `${a}.${b}.` : `${a}/${b}`
  return dots ? `${pad(a)}.${pad(b)}.${d.getFullYear()}` : `${pad(a)}/${pad(b)}/${d.getFullYear()}`
}

/** Uhrzeit: 14:39 oder 2:39 PM */
export const fmtTime = (value: Date | string | number, h12 = hour12()): string =>
  asDate(value).toLocaleTimeString(dateLocale(), { hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', hour12: h12 })

/** Was «Automatisch» auf diesem Gerät ergibt */
export const browserDefaults = (): { order: DateOrder; h12: boolean } => {
  let h12 = false
  try { h12 = new Intl.DateTimeFormat(browser(), { hour: 'numeric' }).resolvedOptions().hour12 ?? false } catch { /* 24 h */ }
  return { order: browserOrder(), h12 }
}

/** Volle Stunde: «15 Uhr», «15 h» oder «3 PM» */
export const fmtHour = (h: number): string => hour12() ? `${h % 12 || 12} ${h < 12 ? 'AM' : 'PM'}` : uiLang() === 'de' ? `${h} Uhr` : uiLang() === 'fr' ? `${h} h` : `${String(h).padStart(2, '0')}:00`

/** Datum mit Namen (Monat ausgeschrieben, Wochentag), in der Reihenfolge der Sprache und Region */
export const textDate = (value: Date | string | number, opts: Intl.DateTimeFormatOptions): string => asDate(value).toLocaleDateString(dateLocale(), opts)

/** Kurzer Wochentag: «Mo», «Mon» */
export const weekday = (value: Date | string | number): string => textDate(value, { weekday: 'short' })
