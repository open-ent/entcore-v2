import { describe, expect, it } from 'vitest';
import { Visible, VisibleType } from '~/models/visible';
import {
  SearchResultMessage,
  advancedSearchQuery,
  dayToEpoch,
  hasCriteria,
  matchesVisible,
  resultPath,
} from './advancedSearch';

describe('recherche avancée', () => {
  it('convertit une journée en début et fin de journée locale', () => {
    const start = dayToEpoch('2026-12-01')!;
    const end = dayToEpoch('2026-12-01', true)!;
    expect(new Date(start).getHours()).toBe(0);
    expect(end - start).toBe(24 * 3600 * 1000 - 1);
    expect(dayToEpoch('01/12/2026')).toBeUndefined();
  });

  it('exige au moins un critère exploitable', () => {
    expect(hasCriteria({})).toBe(false);
    expect(hasCriteria({ search: 'ab' })).toBe(false);
    expect(hasCriteria({ includeTrash: true })).toBe(false);
    expect(hasCriteria({ search: 'stage' })).toBe(true);
    expect(hasCriteria({ correspondents: ['u1'] })).toBe(true);
    expect(hasCriteria({ withAttachment: true })).toBe(true);
    expect(hasCriteria({ dateTo: '2026-12-17' })).toBe(true);
  });

  it('compose la requête avec des correspondants répétés', () => {
    const query = new URLSearchParams(
      advancedSearchQuery({
        search: '  sortie ',
        correspondents: ['u1', 'g2'],
        dateFrom: '2026-12-01',
        withAttachment: true,
        includeTrash: true,
      }),
    );
    expect(query.get('search')).toBe('sortie');
    expect(query.getAll('correspondent')).toEqual(['u1', 'g2']);
    expect(query.get('dateFrom')).toBe(String(dayToEpoch('2026-12-01')));
    expect(query.has('dateTo')).toBe(false);
    expect(query.get('attachment')).toBe('true');
    expect(query.get('trash')).toBe('true');
  });

  it('ouvre chaque résultat dans son dossier', () => {
    const message = (folder: string) =>
      ({ id: 'm1', folder }) as SearchResultMessage;
    expect(resultPath(message('inbox'))).toBe('/inbox/message/m1');
    expect(resultPath(message('outbox'))).toBe('/outbox/message/m1');
    expect(resultPath(message('trash'))).toBe('/trash/message/m1');
    expect(resultPath(message('f-42'))).toBe('/folder/f-42/message/m1');
  });

  it('retrouve un correspondant par son nom ou celui de son enfant', () => {
    const parent = {
      id: 'p1',
      displayName: 'Fontaine Sonia',
      type: VisibleType.User,
      profile: 'Relative',
      usedIn: ['TO'],
      children: [{ id: 'e1', displayName: 'Fontaine Léna' }],
    } as Visible;
    const group = {
      id: 'g1',
      displayName: 'Enseignants du groupe 3ème-1',
      type: VisibleType.Group,
      usedIn: ['TO'],
    } as Visible;
    expect(matchesVisible(parent, 'sonia')).toBe(true);
    expect(matchesVisible(parent, 'sonia fontaine')).toBe(true);
    expect(matchesVisible(parent, 'LENA')).toBe(true);
    expect(matchesVisible(parent, 'antoine')).toBe(false);
    expect(matchesVisible(group, 'ant')).toBe(true);
    expect(matchesVisible(group, 'antoine')).toBe(false);
  });
});
