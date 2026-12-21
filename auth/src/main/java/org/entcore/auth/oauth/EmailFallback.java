package org.entcore.auth.oauth;

import io.vertx.core.json.JsonObject;

import java.util.HashMap;
import java.util.Map;

/**
 * E-mail de substitution renvoyé à certains clients OAuth 2 quand le compte n'a pas d'e-mail.
 *
 * Pourquoi : certaines applications (exemple : Moodle) refusent l'utilisateur dont la réponse de l'ENT n'a pas
 * d'e-mail. Or beaucoup de comptes n'en ont pas (élèves, parents). Pour un client déclaré ici, l'ENT renvoie alors
 * {@code <userId>@<domaine>} à la place d'un e-mail absent. L'adresse n'existe pas : elle sert d'identifiant.
 *
 * Configuration du module auth (une entrée par client, désactivé par défaut) :
 * <pre>
 *   "oauth2-email-fallback": { "moodle-college-nord": "moodle.exemple.fr" }
 * </pre>
 * Avec ce réglage, le client « moodle-college-nord » reçoit {@code 3f2a…c9@moodle.exemple.fr} pour un compte sans
 * e-mail ; un compte qui a un e-mail garde le sien ; les autres clients ne sont pas touchés.
 */
public final class EmailFallback {

	/** Aucune substitution (comportement par défaut). */
	public static final EmailFallback NONE = new EmailFallback(null);

	private final Map<String, String> domainsByClient = new HashMap<>();

	/** @param config objet « identifiant de client -> domaine », ou null. Les entrées vides sont ignorées. */
	public EmailFallback(JsonObject config) {
		if (config == null) {
			return;
		}
		for (String clientId : config.fieldNames()) {
			final Object value = config.getValue(clientId);
			if (!(value instanceof String)) {
				continue;
			}
			String domain = ((String) value).trim();
			if (domain.startsWith("@")) {
				domain = domain.substring(1);
			}
			if (!clientId.trim().isEmpty() && !domain.isEmpty()) {
				domainsByClient.put(clientId, domain);
			}
		}
	}

	/**
	 * Complète l'e-mail de la réponse si le client est concerné et que le compte n'en a pas.
	 *
	 * @param info réponse à renvoyer au client (modifiée en place)
	 * @param clientId identifiant du client OAuth, éventuellement null
	 * @return la même réponse
	 */
	public JsonObject apply(JsonObject info, String clientId) {
		if (info == null || clientId == null) {
			return info;
		}
		final String domain = domainsByClient.get(clientId);
		if (domain == null) {
			return info;
		}
		final String email = info.getString("email");
		if (email != null && !email.trim().isEmpty()) {
			return info;
		}
		String userId = info.getString("userId");
		if (userId == null || userId.trim().isEmpty()) {
			userId = info.getString("id");
		}
		if (userId != null && !userId.trim().isEmpty()) {
			info.put("email", userId + "@" + domain);
		}
		return info;
	}
}
