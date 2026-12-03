import { useEffect, useState } from 'react'
import { BellRing, Check, Copy, Download, Loader2, LogIn } from 'lucide-react'
import { api, langHeaders } from './api'
import { Button } from './ui'
import { APP_APK, APP_RELEASES, Step } from './Invite'
import LoginPage from './pages/LoginPage'
import { t } from './i18n'
import { Logo } from './Logo'

interface AuthState { enabled: boolean; authenticated: boolean; user: string | null }
interface AppCode { code: string; user: string | null; seconds: number }

const android = /Android/i.test(navigator.userAgent)

/** Link, der die App öffnet. Chrome und Firefox unter Android verstehen intent:, ohne App gehts zurück auf diese Seite. */
function appLink(code: AppCode | null): string {
  const q = new URLSearchParams({ server: window.location.origin })
  if (code) { q.set('code', code.code); if (code.user) q.set('user', code.user) }
  if (!android) return `abw://login?${q}`
  const back = `${window.location.origin}/app?app=missing`
  return `intent://login?${q}#Intent;scheme=abw;S.browser_fallback_url=${encodeURIComponent(back)};end`
}

/** Öffentliche Seite zum Verschicken: App laden, installieren, mit einem Tipp anmelden. */
export function AppGuidePage() {
  const [auth, setAuth] = useState<AuthState | null>(null)
  const [code, setCode] = useState<AppCode | null>(null)
  const [login, setLogin] = useState(false)
  const [tab, setTab] = useState<'android' | 'iphone'>(/iPhone|iPad/i.test(navigator.userAgent) ? 'iphone' : 'android')
  const [copied, setCopied] = useState(false)
  const inApp = 'ABWAndroid' in window
  const missing = new URLSearchParams(window.location.search).get('app') === 'missing'
  const check = () => fetch('/api/auth/state', { headers: langHeaders() }).then(r => r.json()).then(setAuth).catch(() => setAuth(null))
  // Den Code gleich holen: ein Link, der erst nach einer Anfrage öffnet, blockiert der Browser oft
  const fetchCode = () => api<AppCode>('/auth/app-code', { method: 'POST' }).then(setCode).catch(() => setCode(null))
  useEffect(() => { check() }, [])
  useEffect(() => { if (auth?.authenticated && auth.enabled && !inApp) fetchCode() }, [auth?.authenticated, auth?.enabled, inApp])
  useEffect(() => {
    // Zurück aus der App: der alte Code ist verbraucht
    const back = () => { if (document.visibilityState === 'visible' && auth?.authenticated && auth.enabled && !inApp) fetchCode() }
    document.addEventListener('visibilitychange', back)
    return () => document.removeEventListener('visibilitychange', back)
  }, [auth?.authenticated, auth?.enabled, inApp])
  useEffect(() => {
    if (!code) return
    const id = window.setTimeout(fetchCode, Math.max(10_000, code.seconds * 1000 - 60_000))
    return () => window.clearTimeout(id)
  }, [code])
  if (login) return <LoginPage onDone={() => { setLogin(false); check() }} />
  const copy = async () => { try { await navigator.clipboard.writeText(window.location.origin); setCopied(true) } catch { setCopied(false) } }
  const tabBtn = (k: 'android' | 'iphone', label: string) => (
    <button type="button" role="tab" aria-selected={tab === k} onClick={() => setTab(k)}
      className={`min-h-10 rounded-lg text-sm font-semibold ${tab === k ? 'bg-accent-strong text-on-accent' : 'text-muted hover:text-text'}`}>{label}</button>
  )
  return (
    <main className="mx-auto min-h-dvh max-w-xl px-4 py-8 sm:py-12">
      <span className="mb-5 block"><Logo size={64} /></span>
      <h1 className="mb-2 font-[family-name:var(--font-display)] text-3xl font-bold tracking-tight">{t('AudioBook Wizarrd aufs Handy')}</h1>
      <p className="mb-5 text-muted">{t('Drei Schritte, etwa zwei Minuten. Danach hörst du mit Sperrbildschirm, offline und mit Benachrichtigungen.')}</p>
      {inApp && <p role="status" className="mb-5 rounded-xl border border-line bg-surface p-4 text-sm">{t('Du bist schon in der App. Diese Seite ist zum Weitergeben gedacht: Schick den Link an alle, die die App einrichten möchten.')}</p>}
      <div role="tablist" aria-label={t('Gerät')} className="mb-5 grid grid-cols-2 gap-1 rounded-xl border border-line bg-surface p-1">
        {tabBtn('android', t('Android'))}{tabBtn('iphone', t('iPhone'))}
      </div>
      {tab === 'android' ? (
        <ol className="space-y-4">
          <Step n={1} title={t('App herunterladen')}>
            <p>{t('Die App kommt direkt von GitHub, nicht aus dem Play Store. Sie ist signiert und aktualisiert sich selbst.')}</p>
            <a href={APP_APK} className="flex min-h-12 items-center justify-center gap-2 rounded-xl bg-accent-strong px-4 font-semibold text-on-accent hover:opacity-90">
              <Download size={18} aria-hidden />{t('App laden')}
            </a>
            <p className="text-xs">{t('Ältere Versionen und Änderungen:')} <a href={APP_RELEASES} className="text-accent hover:underline">{t('Releases auf GitHub')}</a></p>
          </Step>
          <Step n={2} title={t('Installieren')}>
            <p>{t('Tippe auf die geladene Datei. Beim ersten Mal fragt Android, ob der Browser Apps installieren darf:')}</p>
            <ol className="list-decimal space-y-1 pl-5 text-text">
              <li>{t('«Einstellungen» tippen')}</li>
              <li>{t('«Aus dieser Quelle zulassen» einschalten')}</li>
              <li>{t('zurück und «Installieren»')}</li>
            </ol>
          </Step>
          <Step n={3} title={t('Anmelden mit einem Tipp')}>
            {missing && <p role="alert" style={{ color: 'var(--bad)' }}>{t('Die App ist noch nicht installiert oder zu alt (vor 2.12). Installiere sie zuerst, dann tippe hier noch einmal.')}</p>}
            {!auth ? <Loader2 className="animate-spin" aria-label={t('Lädt')} /> : !auth.enabled ? (
              <>
                <p>{t('Öffne die App. Sie fragt nach der Serveradresse; der Knopf trägt sie schon ein.')}</p>
                <a href={appLink(null)} className="flex min-h-12 items-center justify-center gap-2 rounded-xl bg-accent-strong px-4 font-semibold text-on-accent hover:opacity-90"><LogIn size={18} aria-hidden />{t('App öffnen')}</a>
              </>
            ) : auth.authenticated ? (
              <>
                <p>{t('Ist die App installiert, öffnet dieser Knopf sie mit deinem Server und deinem Konto. Du tippst nichts ein; die App fragt nur einmal nach.')}</p>
                {code ? (
                  <a href={appLink(code)} className="flex min-h-14 items-center justify-center gap-2 rounded-xl bg-accent-strong px-4 text-base font-bold text-on-accent hover:opacity-90"><LogIn size={20} aria-hidden />{t('In der App anmelden')}</a>
                ) : <p className="flex items-center gap-2"><Loader2 size={14} className="animate-spin" aria-hidden />{t('Bereitet die Anmeldung vor …')}</p>}
                <p className="flex items-center gap-2 text-xs"><span className="h-2 w-2 rounded-full" style={{ background: 'var(--ok)' }} aria-hidden />{t('als {{v0}} · der Knopf gilt einmal und erneuert sich auf dieser Seite selbst', { v0: auth.user ?? '' })}</p>
              </>
            ) : (
              <>
                <p>{t('Melde dich zuerst hier im Browser an. Danach öffnet ein Knopf die App mit Server und Konto, ohne Eintippen.')}</p>
                <Button variant="primary" onClick={() => setLogin(true)}><LogIn size={15} aria-hidden />{t('Im Browser anmelden')}</Button>
              </>
            )}
            <details className="rounded-xl bg-surface-2 p-3">
              <summary className="cursor-pointer font-semibold text-text">{t('Klappt nicht?')}</summary>
              <div className="mt-3 space-y-3">
                <p>{t('Öffne die App selbst, gib diese Adresse ein und melde dich mit deinem Audiobookshelf-Namen und -Passwort an:')}</p>
                <div className="flex items-center gap-2">
                  <code className="min-w-0 flex-1 truncate rounded-lg bg-surface px-3 py-2 text-text">{window.location.origin}</code>
                  <Button onClick={copy}>{copied ? <Check size={15} aria-hidden /> : <Copy size={15} aria-hidden />}{copied ? t('Kopiert') : t('Kopieren')}</Button>
                </div>
              </div>
            </details>
          </Step>
          <li className="rounded-2xl border border-line bg-surface p-5">
            <h2 className="mb-2 flex items-center gap-3 text-lg font-semibold"><BellRing size={20} aria-hidden className="text-muted" />{t('Damit Meldungen pünktlich kommen')}</h2>
            <ul className="list-disc space-y-1 pl-5 text-sm text-muted">
              <li>{t('Benachrichtigungen erlauben, wenn die App fragt.')}</li>
              <li>{t('Android-Einstellungen → Apps → AudioBook Wizarrd → Akku → «Nicht eingeschränkt». Sonst holt Android Meldungen nachts nur selten ab.')}</li>
            </ul>
          </li>
        </ol>
      ) : (
        <ol className="space-y-4">
          <Step n={1} title={t('In Safari öffnen')}>
            <p>{t('Für das iPhone gibt es keine eigene App. Öffne diese Adresse in Safari und melde dich an:')}</p>
            <a href="/" className="block break-all font-mono text-accent hover:underline">{window.location.origin}</a>
          </Step>
          <Step n={2} title={t('Zum Home-Bildschirm')}>
            <p>{t('Tippe auf «Teilen» und wähle «Zum Home-Bildschirm». Dann startet ABW wie eine App, und der Player spielt mit gesperrtem Bildschirm weiter.')}</p>
          </Step>
        </ol>
      )}
      <p className="mt-6 text-sm text-faint">{t('Lieber eine andere Hörbuch-App? Jede Audiobookshelf-App geht auch, zum Beispiel Absorb. Der Hörstand ist überall derselbe.')}</p>
    </main>
  )
}
