import { odeServices } from "@open-ent/client";

/** Durée et dimensions lues par le navigateur : le Workspace ne les connaît pas, et sans durée le module vidéo n'a pas de frise de découpe. */
export interface VideoProbe {
  durationMs?: number;
  width?: number;
  height?: number;
}

/**
 * Identifiant de la fiche du module vidéo qui travaille sur ce document : la fiche existante que l'utilisateur gère,
 * sinon une fiche créée dans « Mes vidéos » à partir du document (sans ré-encodage).
 * Rejette si le module vidéo refuse (droit de création absent, document illisible).
 */
export const findOrCreateVideo = async (documentId: string, name: string, probe: VideoProbe): Promise<string> => {
  const found = await odeServices.http().get<{ videoId?: string }>(`/video/document/${encodeURIComponent(documentId)}`);
  if (found?.videoId) return found.videoId;
  const created = await odeServices.http().postJson<{ videoId: string }>(`/video/document/${encodeURIComponent(documentId)}/copy`, { name, ...probe });
  return created.videoId;
};

/** Adresse de la fiche dans le module vidéo. Ex. « abc » → /video/id/abc. */
export const videoUrl = (videoId: string) => `/video/id/${encodeURIComponent(videoId)}`;
