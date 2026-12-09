package org.entcore.workspace.controllers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import org.entcore.common.folders.ElementQuery;
import org.entcore.common.folders.impl.DocumentHelper;
import org.entcore.common.storage.Storage;
import org.entcore.common.user.DefaultFunctions;
import org.entcore.common.user.UserInfos;
import org.entcore.common.user.UserUtils;
import org.entcore.common.utils.StringUtils;
import org.entcore.workspace.service.WorkspaceService;

import fr.wseduc.rs.Delete;
import fr.wseduc.rs.Get;
import fr.wseduc.rs.Post;
import fr.wseduc.security.ActionType;
import fr.wseduc.security.SecuredAction;
import fr.wseduc.webutils.http.BaseController;
import fr.wseduc.webutils.request.RequestUtils;
import io.vertx.core.AsyncResult;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Documents de l'espace documentaire possédés par un compte, vus par la plate-forme : la liste
 * de ce qui occupe son quota, et la purge complète.
 *
 * Sécurité sans nouveau workflow (cf. QuotaController) : routes AUTHENTICATED, puis vérification
 * manuelle de SUPER_ADMIN. Volontairement pas d'ouverture à l'ADML : la liste expose les noms des
 * fichiers personnels d'un compte, et la purge est irréversible.
 */
public class UserDocumentsAdminController extends BaseController {

	private final WorkspaceService workspaceService;
	private final Storage storage;

	public UserDocumentsAdminController(WorkspaceService workspaceService, Storage storage) {
		this.workspaceService = workspaceService;
		this.storage = storage;
	}

	/**
	 * Tout ce que possède le compte, corbeille et documents déposés depuis les applications
	 * (`protected`, `public`) compris : ce sont eux qui comptent dans `UserBook.storage`.
	 *
	 * Un identifiant vide est refusé ici plutôt qu'à l'appelant : sans propriétaire, le filtre
	 * disparaît de la requête et la purge porterait sur l'espace documentaire de TOUT LE MONDE.
	 */
	static ElementQuery ownedBy(final String userId) {
		if (StringUtils.isEmpty(userId) || userId.trim().isEmpty()) {
			throw new IllegalArgumentException("user.id.required");
		}
		final ElementQuery query = new ElementQuery(false);
		query.setOwnerIds(new HashSet<>(Collections.singletonList(userId)));
		return query;
	}

	@Get("/admin/user/:userId/documents")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void listUserDocuments(final HttpServerRequest request) {
		final String userId = request.params().get("userId");
		UserUtils.getUserInfos(eb, request, user -> {
			if (!isSuperAdmin(user)) { unauthorized(request); return; }
			final ElementQuery query;
			try {
				query = ownedBy(userId);
			} catch (IllegalArgumentException e) {
				badRequest(request, e.getMessage());
				return;
			}
			query.setProjection(new HashSet<>(Arrays.asList("_id", "name", "eType", "eParent", "application",
					"protected", "public", "deleted", "created", "modified", "metadata", "isShared")));
			workspaceService.findByQuery(query, null, res -> {
				if (res.failed()) {
					renderError(request, new JsonObject().put("error", res.cause().getMessage()));
					return;
				}
				final JsonArray documents = res.result();
				long size = 0L;
				int files = 0;
				for (Object o : documents) {
					final JsonObject doc = (JsonObject) o;
					if (DocumentHelper.isFile(doc)) {
						files++;
						size += DocumentHelper.getFileSize(doc);
					}
				}
				renderJson(request, new JsonObject().put("userId", userId).put("files", files)
						.put("size", size).put("documents", documents));
			});
		});
	}

	/**
	 * Contenu d'un fichier du compte, pour que le super-admin le consulte depuis la liste. Le
	 * document doit appartenir au compte : l'identifiant seul ne suffit pas. Toujours servi en
	 * pièce jointe ; c'est le dashboard qui décide de l'afficher en ligne.
	 */
	@Get("/admin/user/:userId/document/:id")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void getUserDocument(final HttpServerRequest request) {
		final String userId = request.params().get("userId");
		final String id = request.params().get("id");
		UserUtils.getUserInfos(eb, request, user -> {
			if (!isSuperAdmin(user)) { unauthorized(request); return; }
			final ElementQuery query;
			try {
				query = ownedBy(userId);
			} catch (IllegalArgumentException e) {
				badRequest(request, e.getMessage());
				return;
			}
			if (StringUtils.isEmpty(id) || id.trim().isEmpty()) { badRequest(request, "document.id.required"); return; }
			query.setIds(Collections.singletonList(id));
			workspaceService.findByQuery(query, null, res -> {
				if (res.failed()) {
					renderError(request, new JsonObject().put("error", res.cause().getMessage()));
					return;
				}
				final JsonObject doc = res.result().isEmpty() ? null : res.result().getJsonObject(0);
				final String file = doc == null || !DocumentHelper.isFile(doc) ? null : DocumentHelper.getFileId(doc);
				if (StringUtils.isEmpty(file)) { notFound(request); return; }
				log.info("[Workspace] Consultation du document " + id + " de " + userId + " par " + user.getUserId());
				request.response().putHeader("X-Content-Type-Options", "nosniff");
				storage.sendFile(file, doc.getString("name"), request, false, DocumentHelper.getMetadata(doc));
			});
		});
	}

	@Delete("/admin/user/:userId/documents")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void deleteUserDocuments(final HttpServerRequest request) {
		final String userId = request.params().get("userId");
		UserUtils.getUserInfos(eb, request, user -> {
			if (!isSuperAdmin(user)) { unauthorized(request); return; }
			final ElementQuery query;
			try {
				query = ownedBy(userId);
			} catch (IllegalArgumentException e) {
				badRequest(request, e.getMessage());
				return;
			}
			// Sans utilisateur courant : aucun filtre de partage, et le quota est rendu au
			// propriétaire de chaque fichier supprimé (cf. FolderManagerWithQuota). Les révisions
			// suivent via DefaultWorkspaceService.afterDelete.
			workspaceService.deleteByQuery(query, Optional.empty(), res -> {
				if (res.failed()) {
					log.error("[Workspace] Purge des documents de " + userId + " par " + user.getUserId()
							+ " en échec", res.cause());
					renderError(request, new JsonObject().put("error", res.cause().getMessage()));
					return;
				}
				final JsonArray deleted = res.result();
				long size = 0L;
				int files = 0;
				for (Object o : deleted) {
					final JsonObject doc = (JsonObject) o;
					if (DocumentHelper.isFile(doc)) {
						files++;
						size += DocumentHelper.getFileSize(doc);
					}
				}
				log.info("[Workspace] Purge des documents de " + userId + " par " + user.getUserId() + " : "
						+ files + " fichier(s), " + size + " octet(s)");
				renderJson(request, new JsonObject().put("userId", userId).put("files", files)
						.put("size", size).put("number", deleted.size()));
			});
		});
	}

	/**
	 * Action sur une sélection de documents possédés par le compte : `delete` (définitif, quota
	 * rendu), `trash` (corbeille) ou `restore`. Corps : `{ "ids": [...] }`. Les identifiants sont
	 * d'abord confrontés à ce que possède le compte : un document d'un autre compte est ignoré.
	 */
	@Post("/admin/user/:userId/documents/:action")
	@SecuredAction(value = "", type = ActionType.AUTHENTICATED)
	public void actOnUserDocuments(final HttpServerRequest request) {
		final String userId = request.params().get("userId");
		final String action = request.params().get("action");
		if (!"delete".equals(action) && !"trash".equals(action) && !"restore".equals(action)) {
			badRequest(request, "action.unknown");
			return;
		}
		UserUtils.getUserInfos(eb, request, user -> {
			if (!isSuperAdmin(user)) { unauthorized(request); return; }
			RequestUtils.bodyToJson(request, body -> {
				final Set<String> requested = selectedIds(body);
				final ElementQuery query;
				try {
					query = ownedBy(userId);
				} catch (IllegalArgumentException e) {
					badRequest(request, e.getMessage());
					return;
				}
				if (requested.isEmpty()) { badRequest(request, "ids.required"); return; }
				query.setIds(requested);
				if ("delete".equals(action)) {
					deleteSelection(request, user, userId, query);
					return;
				}
				query.setProjection(new HashSet<>(Arrays.asList("_id")));
				workspaceService.findByQuery(query, null, found -> {
					if (found.failed()) {
						renderError(request, new JsonObject().put("error", found.cause().getMessage()));
						return;
					}
					final Set<String> owned = new HashSet<>();
					for (Object o : found.result()) owned.add(((JsonObject) o).getString("_id"));
					if (owned.isEmpty()) {
						renderJson(request, new JsonObject().put("userId", userId).put("files", 0));
						return;
					}
					// Le gestionnaire de dossiers filtre sur le propriétaire (ou un partage) et note
					// l'auteur de la mise à la corbeille : on agit au nom du compte, déjà vérifié
					// propriétaire de chaque identifiant.
					final UserInfos owner = new UserInfos();
					owner.setUserId(userId);
					owner.setGroupsIds(new ArrayList<>());
					final boolean trash = "trash".equals(action);
					final Handler<AsyncResult<JsonArray>> done = res -> {
						if (res.failed()) {
							renderError(request, new JsonObject().put("error", res.cause().getMessage()));
							return;
						}
						log.info("[Workspace] " + (trash ? "Mise à la corbeille" : "Restauration") + " de "
								+ owned.size() + " document(s) de " + userId + " par " + user.getUserId());
						renderJson(request, new JsonObject().put("userId", userId).put("files", owned.size()));
					};
					if (trash) workspaceService.trashAll(owned, owner, done);
					else workspaceService.restoreAll(owned, owner, done);
				});
			});
		});
	}

	private void deleteSelection(final HttpServerRequest request, final UserInfos user, final String userId,
			final ElementQuery query) {
		workspaceService.deleteByQuery(query, Optional.empty(), res -> {
			if (res.failed()) {
				log.error("[Workspace] Suppression de documents de " + userId + " par " + user.getUserId()
						+ " en échec", res.cause());
				renderError(request, new JsonObject().put("error", res.cause().getMessage()));
				return;
			}
			long size = 0L;
			int files = 0;
			for (Object o : res.result()) {
				final JsonObject doc = (JsonObject) o;
				if (DocumentHelper.isFile(doc)) {
					files++;
					size += DocumentHelper.getFileSize(doc);
				}
			}
			log.info("[Workspace] Suppression de documents de " + userId + " par " + user.getUserId() + " : "
					+ files + " fichier(s), " + size + " octet(s)");
			renderJson(request, new JsonObject().put("userId", userId).put("files", files).put("size", size));
		});
	}

	/** Identifiants non vides du corps `{ "ids": [...] }`. */
	static Set<String> selectedIds(final JsonObject body) {
		final Set<String> ids = new HashSet<>();
		final JsonArray raw = body == null ? null : body.getJsonArray("ids");
		if (raw == null) return ids;
		for (Object o : raw) {
			if (o instanceof String && !((String) o).trim().isEmpty()) ids.add((String) o);
		}
		return ids;
	}

	private boolean isSuperAdmin(final UserInfos user) {
		return user != null && user.getFunctions() != null
				&& user.getFunctions().containsKey(DefaultFunctions.SUPER_ADMIN);
	}

}
