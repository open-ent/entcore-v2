package org.entcore.common.user;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.neo4j.Neo4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Comptes de démonstration : partagés entre visiteurs, ils ne doivent ni importer ou créer des
 * utilisateurs, ni attribuer de fonction, ni restaurer un compte supprimé, ni ouvrir une
 * assistance. Sinon un visiteur se crée ses propres administrateurs, qui gardent l'accès une fois
 * le lien de démonstration expiré, et fait revenir ce qu'on a supprimé.
 *
 * <p>Est un compte de démonstration, comme pour le dashboard ({@code server/demo-account.ts}) :</p>
 * <ul>
 *   <li>un compte aux identifiants verrouillés ({@code lockedCredentials}) ;</li>
 *   <li>ou un compte rattaché UNIQUEMENT à des établissements de démonstration, marqués
 *       {@code demo = true} sur le nœud {@code Structure} par l'écran « Comptes de démonstration »
 *       du dashboard (/admin/demo).</li>
 * </ul>
 * <p>Le super-administrateur n'est jamais concerné. En cas d'erreur de lecture, on refuse : une
 * action empêchée se rejoue, une action faite par un visiteur doit être défaite à la main.</p>
 */
public final class DemoAccounts {

	private static final String QUERY =
			"MATCH (u:User {id: $userId}) " +
			"OPTIONAL MATCH (s:Structure) WHERE s.id IN $structures " +
			"RETURN u.lockedCredentials AS locked, count(s) AS total, " +
			"sum(CASE WHEN s.demo = true THEN 1 ELSE 0 END) AS demo";

	private DemoAccounts() {}

	public static boolean isSuperAdmin(UserInfos user) {
		final Map<String, UserInfos.Function> functions = user.getFunctions();
		return functions != null && functions.containsKey(DefaultFunctions.SUPER_ADMIN);
	}

	/**
	 * Répond {@code true} si l'appelant n'est pas un compte de démonstration. Ne touche pas au
	 * flux de la requête : à appeler quand elle est déjà mise en pause (ou déjà lue).
	 */
	public static void notDemo(final UserInfos user, final Handler<Boolean> handler) {
		if (user == null) {
			handler.handle(false);
			return;
		}
		if (isSuperAdmin(user)) {
			handler.handle(true);
			return;
		}
		final List<String> structures = user.getStructures() != null ? user.getStructures() : new ArrayList<>();
		final JsonObject params = new JsonObject()
				.put("userId", user.getUserId())
				.put("structures", new JsonArray(new ArrayList<>(structures)));
		Neo4j.getInstance().execute(QUERY, params, r -> {
			final JsonArray res = r.body().getJsonArray("result");
			if (!"ok".equals(r.body().getString("status")) || res == null || res.size() != 1) {
				handler.handle(false);
				return;
			}
			final JsonObject row = res.getJsonObject(0);
			final boolean locked = Boolean.TRUE.equals(row.getValue("locked"));
			final long total = asLong(row.getValue("total"));
			final long demo = asLong(row.getValue("demo"));
			handler.handle(!(locked || (total > 0 && demo == total)));
		});
	}

	/** Comme {@link #notDemo(UserInfos, Handler)}, en mettant la requête en pause le temps de la lecture. */
	public static void notDemo(final HttpServerRequest request, final UserInfos user, final Handler<Boolean> handler) {
		if (user != null && isSuperAdmin(user)) {
			handler.handle(true);
			return;
		}
		request.pause();
		notDemo(user, ok -> {
			request.resume();
			handler.handle(ok);
		});
	}

	private static long asLong(Object v) {
		return v instanceof Number ? ((Number) v).longValue() : 0L;
	}
}
