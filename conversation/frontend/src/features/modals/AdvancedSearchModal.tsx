import {
  Badge,
  Button,
  Checkbox,
  FormControl,
  Input,
  Label,
  Loading,
  Modal,
  useDate,
} from '@open-ent/react';
import { IconClose, IconPaperclip } from '@open-ent/react/icons';
import { FormEvent, useEffect, useState } from 'react';
import './AdvancedSearchModal.css';
import { useNavigate } from 'react-router-dom';
import { useI18n } from '~/hooks/useI18n';
import { Visible, VisibleType } from '~/models/visible';
import RecipientListAvatar from '~/features/message-edit/components/RecipientListAvatar';
import { messageService, searchFolder, useFoldersTree } from '~/services';
import {
  AdvancedSearchCriteria,
  SearchResultMessage,
  hasCriteria,
  matchesVisible,
  resultPath,
} from '~/services/api/advancedSearch';
import { useSearchVisible } from '~/services/queries/user';

interface AdvancedSearchModalProps {
  onClose: () => void;
}

/**
 * Recherche avancée dans la messagerie : tous les dossiers à la fois, filtrés
 * par correspondant, période, mots et pièce jointe. Chaque résultat indique
 * son dossier et s'ouvre dans celui-ci.
 */
export function AdvancedSearchModal({ onClose }: AdvancedSearchModalProps) {
  const { t, common_t } = useI18n();
  const navigate = useNavigate();
  const { formatDate } = useDate();
  const { searchVisible } = useSearchVisible();
  const { data: foldersTree } = useFoldersTree();

  const [criteria, setCriteria] = useState<AdvancedSearchCriteria>({});
  const [correspondents, setCorrespondents] = useState<Visible[]>([]);
  const [lookup, setLookup] = useState('');
  const [suggestions, setSuggestions] = useState<Visible[]>([]);
  const [results, setResults] = useState<SearchResultMessage[] | undefined>();
  const [isSearching, setIsSearching] = useState(false);
  const [error, setError] = useState(false);

  // Suggestions de correspondants, à partir de 3 caractères.
  useEffect(() => {
    const text = lookup.trim();
    if (text.length < 3) {
      setSuggestions([]);
      return;
    }
    let cancelled = false;
    const timer = setTimeout(() => {
      searchVisible(text)
        .then((found) => {
          if (cancelled) return;
          const chosen = new Set(correspondents.map((c) => c.id));
          setSuggestions(
            found
              .filter((v) => !chosen.has(v.id) && matchesVisible(v, text))
              .slice(0, 8),
          );
        })
        .catch(() => !cancelled && setSuggestions([]));
    }, 300);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [lookup, correspondents]);

  const update = (patch: Partial<AdvancedSearchCriteria>) =>
    setCriteria((previous) => ({ ...previous, ...patch }));

  const addCorrespondent = (visible: Visible) => {
    setCorrespondents((previous) => [...previous, visible]);
    setLookup('');
    setSuggestions([]);
  };

  const removeCorrespondent = (id: string) =>
    setCorrespondents((previous) => previous.filter((c) => c.id !== id));

  const fullCriteria: AdvancedSearchCriteria = {
    ...criteria,
    correspondents: correspondents.map((c) => c.id),
  };
  const canSearch = hasCriteria(fullCriteria);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!canSearch) return;
    setIsSearching(true);
    setError(false);
    try {
      setResults(await messageService.search(fullCriteria));
    } catch {
      setError(true);
      setResults(undefined);
    } finally {
      setIsSearching(false);
    }
  };

  const folderLabel = (folder: string) => {
    if (['inbox', 'outbox', 'trash'].includes(folder)) {
      return t(`${folder}.folder`);
    }
    const found = foldersTree ? searchFolder(folder, foldersTree) : undefined;
    return found?.folder.name ?? t('advanced.search.folder.personal');
  };

  const correspondentLabel = (message: SearchResultMessage) => {
    if (message.folder === 'outbox') {
      const names = [
        ...(message.to?.users ?? []).map((u) => u.displayName),
        ...(message.to?.groups ?? []).map((g) => g.displayName),
      ];
      return `${t('advanced.search.to')} ${names.join(', ')}`;
    }
    return message.from?.displayName ?? '';
  };

  const openResult = (message: SearchResultMessage) => {
    onClose();
    navigate(resultPath(message));
  };

  return (
    <Modal
      size="lg"
      id="modalAdvancedSearch"
      isOpen={true}
      onModalClose={onClose}
    >
      <Modal.Header onModalClose={onClose}>
        {t('advanced.search.title')}
      </Modal.Header>
      <Modal.Body>
        <form
          id="advancedSearchForm"
          onSubmit={handleSubmit}
          className="d-flex flex-column gap-16"
          data-testid="advanced-search-form"
        >
          <FormControl id="advancedSearchCorrespondent">
            <Label>{t('advanced.search.correspondent')}</Label>
            {correspondents.length > 0 && (
              <div className="d-flex flex-wrap gap-8 mb-8">
                {correspondents.map((c) => (
                  <span
                    key={c.id}
                    className="d-inline-flex align-items-center gap-4 px-8 py-4 rounded bg-primary-200"
                    data-testid="advanced-search-correspondent"
                  >
                    {c.displayName}
                    <button
                      type="button"
                      className="border-0 bg-transparent p-0 d-inline-flex"
                      aria-label={`${t('advanced.search.remove')} ${c.displayName}`}
                      onClick={() => removeCorrespondent(c.id)}
                    >
                      <IconClose width={14} height={14} />
                    </button>
                  </span>
                ))}
              </div>
            )}
            <Input
              size="md"
              type="text"
              autoComplete="off"
              placeholder={t('advanced.search.correspondent.placeholder')}
              value={lookup}
              onChange={(e) => setLookup(e.target.value)}
              data-testid="advanced-search-correspondent-input"
            />
            {suggestions.length > 0 && (
              <ul
                className="list-unstyled border rounded mt-4 mb-0 py-4 bg-white"
                role="listbox"
                aria-label={t('advanced.search.correspondent')}
              >
                {suggestions.map((v) => (
                  <li key={v.id}>
                    <button
                      type="button"
                      role="option"
                      aria-selected={false}
                      className="advanced-search-suggestion d-flex align-items-center gap-8 w-100 text-start border-0 bg-transparent px-12 py-8"
                      onClick={() => addCorrespondent(v)}
                      data-testid="advanced-search-suggestion"
                    >
                      <RecipientListAvatar id={v.id} type={v.type} />
                      <span className="d-flex flex-column small">
                        <strong>
                          {v.displayName}
                          {v.type === VisibleType.User && v.profile && (
                            <span
                              className={`user-profile-${v.profile.toLowerCase()} fw-normal`}
                            >
                              {' - '}
                              {common_t(v.profile)}
                            </span>
                          )}
                        </strong>
                        {v.profile === 'Relative' && !!v.children?.length && (
                          <span className="text-gray-700">
                            {t('visible.childrens')}
                            {v.children.map((c) => c.displayName).join(', ')}
                          </span>
                        )}
                        {v.profile === 'Student' && !!v.relatives?.length && (
                          <span className="text-gray-700">
                            {t('visible.relatives')}
                            {v.relatives.map((r) => r.displayName).join(', ')}
                          </span>
                        )}
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </FormControl>

          <div className="d-flex flex-wrap gap-16">
            <FormControl id="advancedSearchFrom" className="flex-fill">
              <Label>{t('advanced.search.date.from')}</Label>
              <Input
                size="md"
                type="date"
                value={criteria.dateFrom ?? ''}
                onChange={(e) => update({ dateFrom: e.target.value })}
              />
            </FormControl>
            <FormControl id="advancedSearchTo" className="flex-fill">
              <Label>{t('advanced.search.date.to')}</Label>
              <Input
                size="md"
                type="date"
                value={criteria.dateTo ?? ''}
                onChange={(e) => update({ dateTo: e.target.value })}
              />
            </FormControl>
          </div>

          <FormControl id="advancedSearchWords">
            <Label>{t('advanced.search.words')}</Label>
            <Input
              size="md"
              type="text"
              autoComplete="off"
              placeholder={t('search.placeholder.focused')}
              value={criteria.search ?? ''}
              onChange={(e) => update({ search: e.target.value })}
            />
          </FormControl>

          <div className="d-flex flex-wrap gap-24">
            <Checkbox
              id="advancedSearchAttachment"
              label={t('advanced.search.attachment')}
              checked={!!criteria.withAttachment}
              onChange={(e) => update({ withAttachment: e.target.checked })}
            />
            <Checkbox
              id="advancedSearchTrash"
              label={t('advanced.search.trash')}
              checked={!!criteria.includeTrash}
              onChange={(e) => update({ includeTrash: e.target.checked })}
            />
          </div>
        </form>

        <div className="mt-24" aria-live="polite">
          {isSearching && <Loading isLoading={true} />}
          {error && <p className="text-danger">{t('advanced.search.error')}</p>}
          {!isSearching && results !== undefined && (
            <>
              <p className="fw-bold" data-testid="advanced-search-count">
                {results.length === 0
                  ? t('advanced.search.none')
                  : t('advanced.search.count', {
                      count: results[0].count ?? results.length,
                    })}
              </p>
              <ul
                className="list-unstyled d-flex flex-column gap-4 mb-0"
                data-testid="advanced-search-results"
              >
                {results.map((message) => (
                  <li key={message.id}>
                    <button
                      type="button"
                      className="advanced-search-suggestion w-100 text-start border rounded bg-transparent px-12 py-8 d-flex flex-column gap-4"
                      onClick={() => openResult(message)}
                      data-testid="advanced-search-result"
                    >
                      <span className="d-flex justify-content-between gap-8 small text-gray-700">
                        <span className="d-flex align-items-center gap-8">
                          <Badge
                            variant={{
                              type: 'content',
                              level: 'info',
                            }}
                          >
                            {folderLabel(message.folder)}
                          </Badge>
                          <span className="text-truncate">
                            {correspondentLabel(message)}
                          </span>
                        </span>
                        {message.date && (
                          <span className="text-nowrap">
                            {formatDate(message.date, 'LL')}
                          </span>
                        )}
                      </span>
                      <span className="d-flex align-items-center gap-8 text-body">
                        {message.hasAttachment && (
                          <IconPaperclip
                            width={16}
                            height={16}
                            aria-label={t('advanced.search.attachment')}
                          />
                        )}
                        <span className={message.unread ? 'fw-bold' : ''}>
                          {message.subject || t('nosubject')}
                        </span>
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            </>
          )}
        </div>
      </Modal.Body>
      <Modal.Footer>
        <Button
          type="button"
          color="tertiary"
          variant="ghost"
          onClick={onClose}
        >
          {common_t('close')}
        </Button>
        <Button
          type="submit"
          form="advancedSearchForm"
          color="primary"
          variant="filled"
          isLoading={isSearching}
          disabled={!canSearch || isSearching}
          data-testid="advanced-search-submit"
        >
          {t('advanced.search.submit')}
        </Button>
      </Modal.Footer>
    </Modal>
  );
}
