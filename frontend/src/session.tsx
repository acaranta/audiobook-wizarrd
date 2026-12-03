import { createContext, useContext } from 'react'
import type { Lang } from './api'

export interface Me { id: number; user: string | null; role: 'admin' | 'user'; langs: Lang[] }
export const MeContext = createContext<Me>({ id: 1, user: null, role: 'admin', langs: ['en', 'de'] })
/** Der angemeldete Benutzer. Benutzer ohne Administratorrolle sehen weder «Prüfen» noch «Aufgaben» und wählen keine Treffer von Hand. */
export const useMe = () => useContext(MeContext)
export const useAdmin = () => useContext(MeContext).role === 'admin'
/** Sprachen mit eingerichteter Bibliothek; Sprachwahl erscheint nur bei mehreren. */
export const useLangs = () => useContext(MeContext).langs

// Audible-Store je Sprache (Einstellung des Servers), für Links auf die Produktseite
let sites: Record<string, string> = { en: 'audible.com', de: 'audible.de', fr: 'audible.fr' }
export const setAudibleSites = (s?: Record<string, string>) => { if (s) sites = { ...sites, ...s } }
export const audibleUrl = (lang: string, asin: string) => `https://www.${sites[lang] ?? sites.en}/pd/${asin}`
