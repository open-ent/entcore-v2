import { MessageMetadata } from '~/models';
import { Visible } from '~/models/visible';

/** Critères de la recherche avancée dans la messagerie. */
export interface AdvancedSearchCriteria {
  /** Mots recherchés dans l'objet et le corps (3 caractères minimum). */
  search?: string;
  /** Ids des correspondants (utilisateurs ou groupes). */
  correspondents?: string[];
  /** Début de période, au format AAAA-MM-JJ (inclus). */
  dateFrom?: string;
  /** Fin de période, au format AAAA-MM-JJ (incluse, jusqu'à 23 h 59). */
  dateTo?: string;
  withAttachment?: boolean;
  includeTrash?: boolean;
  page?: number;
}

/** Message renvoyé par la recherche avancée, avec le dossier où il se trouve. */
export interface SearchResultMessage extends MessageMetadata {
  /** inbox, outbox, trash, ou l'id d'un dossier personnel. */
  folder: string;
}

const SYSTEM_FOLDERS = ['inbox', 'outbox', 'trash'];

/** Convertit une date AAAA-MM-JJ en millisecondes (heure locale), début ou fin de journée. */
export function dayToEpoch(day: string, endOfDay = false): number | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day);
  if (!match) return undefined;
  const [, y, m, d] = match.map(Number);
  const date = endOfDay
    ? new Date(y, m - 1, d, 23, 59, 59, 999)
    : new Date(y, m - 1, d, 0, 0, 0, 0);
  return date.getTime();
}

/** Vrai si au moins un critère exploitable est renseigné. */
export function hasCriteria(criteria: AdvancedSearchCriteria): boolean {
  return (
    (criteria.search?.trim().length ?? 0) >= 3 ||
    (criteria.correspondents?.length ?? 0) > 0 ||
    dayToEpoch(criteria.dateFrom ?? '') !== undefined ||
    dayToEpoch(criteria.dateTo ?? '') !== undefined ||
    !!criteria.withAttachment
  );
}

/** Chaîne de requête de `GET /conversation/api/search/messages`. */
export function advancedSearchQuery(criteria: AdvancedSearchCriteria): string {
  const params = new URLSearchParams();
  const search = criteria.search?.trim();
  if (search && search.length >= 3) params.set('search', search);
  (criteria.correspondents ?? []).forEach((id) =>
    params.append('correspondent', id),
  );
  const from = dayToEpoch(criteria.dateFrom ?? '');
  if (from !== undefined) params.set('dateFrom', String(from));
  const to = dayToEpoch(criteria.dateTo ?? '', true);
  if (to !== undefined) params.set('dateTo', String(to));
  if (criteria.withAttachment) params.set('attachment', 'true');
  if (criteria.includeTrash) params.set('trash', 'true');
  if (criteria.page) params.set('page', String(criteria.page));
  return params.toString();
}

/** Chemin (relatif au routeur) qui ouvre un résultat dans son dossier. */
export function resultPath(message: SearchResultMessage): string {
  const folder = message.folder || 'inbox';
  return SYSTEM_FOLDERS.includes(folder)
    ? `/${folder}/message/${message.id}`
    : `/folder/${folder}/message/${message.id}`;
}

function normalize(value: string): string {
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase();
}

/**
 * Vrai si chaque mot saisi figure dans le nom du correspondant, ou dans celui d'un de ses
 * enfants ou parents (on retrouve une famille en tapant le nom de l'élève).
 */
export function matchesVisible(visible: Visible, typed: string): boolean {
  const words = normalize(typed).split(/\s+/).filter(Boolean);
  if (!words.length) return false;
  const names = [
    visible.displayName,
    ...(visible.children ?? []).map((c) => c.displayName),
    ...(visible.relatives ?? []).map((r) => r.displayName),
  ]
    .filter(Boolean)
    .map(normalize);
  return names.some((name) => words.every((word) => name.includes(word)));
}
