/* Copyright © "Open Digital Education", 2014
 *
 * This program is published by "Open Digital Education".
 * You must indicate the name of the software and the company in any production /contribution
 * using the software and indicate on the home page of the software industry in question,
 * "powered by Open Digital Education" with a reference to the website: https://opendigitaleducation.com/.
 *
 * This program is free software, licensed under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, version 3 of the License.
 *
 * You can redistribute this application and/or modify it since you respect the terms of the GNU Affero General Public License.
 * If you modify the source code and then use this modified source code in your creation, you must make available the source code of your modifications.
 *
 * You should have received a copy of the GNU Affero General Public License along with the software.
 * If not, please see : <http://www.gnu.org/licenses/>. Full compliance requires reading the terms of this license and following its directives.

 *
 */

package org.entcore.auth.oauth;

import org.entcore.auth.services.SafeRedirectionService;

import io.vertx.core.http.HttpServerRequest;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public class OAuthAuthorizationResponse {

	public static void code(HttpServerRequest request,
			String redirectUri, String code, String state, String nonce) {
		doRedirect(request, redirectUri, codeParams(code, state, nonce));
	}

	/**
	 * Paramètres de l'adresse de retour d'une autorisation réussie. Chaque valeur est encodée : le « state » est
	 * choisi par le client et peut contenir « ? », « & » ou « = ». Exemple (Moodle) : le state
	 * « /auth/oauth2/login.php?wantsurl&sesskey=abc&id=5 » doit revenir en un seul paramètre
	 * (state=%2Fauth%2Foauth2%2Flogin.php%3Fwantsurl%26sesskey%3Dabc%26id%3D5) ; non encodé, ses « & » étaient lus comme
	 * des paramètres de l'adresse et le client perdait sa session (« session échue »).
	 */
	static String codeParams(String code, String state, String nonce) {
		String params = "code=" + encode(code);
		if (state != null && !state.trim().isEmpty()) {
			params += "&state=" + encode(state);
		}
		if (nonce != null && !nonce.trim().isEmpty()) {
			params += "&nonce=" + encode(nonce);
		}
		return params;
	}

	/**
	 * Adresse de retour vers /auth/oauth2/auth une fois l'usager connecté. Le « state » est facultatif en OAuth2
	 * (RFC 6749, §4.1.1) : absent, il est omis de l'adresse, comme dans codeParams. Avant ce correctif, un client
	 * qui n'en envoyait pas (ex. /auth/oauth2/auth?client_id=GlpiSSO&response_type=code&redirect_uri=…&scope=openid)
	 * provoquait une NullPointerException non traitée : la requête restait sans réponse.
	 */
	public static String loginPath(String responseType, String clientId, String redirectUri, String scope,
			String state, String nonce) {
		final StringBuilder path = new StringBuilder("/auth/oauth2/auth?");
		if (state != null && !state.trim().isEmpty()) {
			path.append("state=").append(encode(state)).append('&');
		}
		path.append("scope=").append(encode(scope))
				.append("&response_type=").append(encode(responseType))
				.append("&redirect_uri=").append(encode(redirectUri))
				.append("&client_id=").append(encode(clientId));
		if (nonce != null && !nonce.isEmpty()) {
			path.append("&nonce=").append(encode(nonce));
		}
		return path.toString();
	}

	public static void invalidRequest(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "invalid_request", state);
	}

	public static void unauthorizedClient(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "unauthorized_client", state);
	}

	public static void accessDenied(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "access_denied", state);
	}

	public static void unsupportedResponseType(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "unsupported_response_type", state);
	}

	public static void invalidScope(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "invalid_scope", state);
	}

	public static void serverError(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "server_error", state);
	}

	public static void temporarilyUnavailable(HttpServerRequest request, String redirectUri, String state) {
		error(request, redirectUri, "temporarily_unavailable", state);
	}

	private static void error(HttpServerRequest request, String redirectUri, String error, String state) {
		doRedirect(request, redirectUri, errorParams(error, state));
	}

	/** Paramètres de l'adresse de retour d'une erreur ; le « state » est encodé comme pour {@link #codeParams}. */
	static String errorParams(String error, String state) {
		String params = "error=" + error;
		if (state != null && !state.trim().isEmpty()) {
			params += "&state=" + encode(state);
		}
		return params;
	}

	private static String encode(String value) {
		return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
	}

	private static void doRedirect(HttpServerRequest request, String redirectUri, String params) {
		final SafeRedirectionService redirectionService = SafeRedirectionService.getInstance();
//		String p;
//		try {
//			p = URLEncoder.encode(params, "UTF-8");
//		} catch (UnsupportedEncodingException e) {
//			p = params;
//		}
		final String redirectUrl = (redirectUri != null && redirectUri.contains("?")) ?
				redirectUri + "&" + params : redirectUri + "?" + params;
		redirectionService.redirect(request, redirectUrl, "");
	}

}
