/*
 * Copyright © "Open Digital Education", 2016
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

 */

package org.entcore.common.email;

import fr.wseduc.webutils.collections.SharedDataHelper;
import fr.wseduc.webutils.email.EmailSender;
import fr.wseduc.webutils.email.SMTPSender;
import fr.wseduc.webutils.email.SendInBlueSender;
import fr.wseduc.webutils.email.GoMailSender;
import fr.wseduc.webutils.exception.InvalidConfigurationException;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.core.logging.Logger;
import io.vertx.core.logging.LoggerFactory;

import org.entcore.common.email.impl.PostgresEmailSender;

import java.net.URISyntaxException;

public class EmailFactory {
	public static final int PRIORITY_VERY_LOW = -2;
	public static final int PRIORITY_LOW = -1;
	public static final int PRIORITY_NORMAL = 0;
	public static final int PRIORITY_HIGH = 1;
	public static final int PRIORITY_VERY_HIGH = 2;
	private Vertx vertx;
	private JsonObject config;
	private JsonObject moduleConfig;
	private JsonObject sharedSenderNames;
	private final Logger log = LoggerFactory.getLogger(EmailFactory.class);

	private static class EmailFactoryHolder {
		private static final EmailFactory instance = new EmailFactory();
	}

	private EmailFactory() {}

	public void init(Vertx vertx, Promise<EmailFactory> initPromise) {
		init(vertx, null, initPromise);
	}

	public void init(Vertx vertx, JsonObject config, Promise<EmailFactory> initPromise) {
		this.vertx = vertx;
		this.sharedSenderNames = null;
		if (config != null && config.getJsonObject("emailConfig") != null) {
			this.config = config.getJsonObject("emailConfig");
			this.moduleConfig = config;
			if (this.config.getValue("senderNames") instanceof JsonObject) {
				initPromise.complete(this);
				return;
			}
			// Les noms d'expéditeur se déclarent une fois, dans l'emailConfig partagé.
			final SharedDataHelper sharedDataHelper = SharedDataHelper.getInstance();
			sharedDataHelper.init(vertx);
			sharedDataHelper.<String, String>getLocal("server", "emailConfig").onComplete(ar -> {
				try {
					final Object names = ar.succeeded() && ar.result() != null
							? new JsonObject(ar.result()).getValue("senderNames") : null;
					if (names instanceof JsonObject) {
						this.sharedSenderNames = (JsonObject) names;
					}
				} catch (RuntimeException e) {
					log.warn("Unreadable shared emailConfig.senderNames", e);
				}
				initPromise.complete(this);
			});
		} else {
			final SharedDataHelper sharedDataHelper = SharedDataHelper.getInstance();
			sharedDataHelper.init(vertx);
			sharedDataHelper.<String, String>getLocal("server", "emailConfig").onSuccess(s -> {
				if (s != null) {
					this.config = new JsonObject(s);
					this.moduleConfig = this.config;
				} else {
					this.config = null;
					this.moduleConfig = null;
				}
				initPromise.complete(this);
			}).onFailure(ex -> {
				log.error("Error when init UserValidationFactory from async map server", ex);
				initPromise.fail(ex);
			});
		}
	}

	public static Future<EmailFactory> build(Vertx vertx) {
		return build(vertx, null);
	}

	public static Future<EmailFactory> build(Vertx vertx, JsonObject config) {
		final Promise<EmailFactory> promise = Promise.promise();
		final EmailFactory emailFactory = getInstance();
		emailFactory.init(vertx, config, promise);
		return promise.future();
	}

	public static EmailFactory getInstance() {
		return EmailFactoryHolder.instance;
	}

	public EmailSender getSender() {
		return getSenderWithPriority(PRIORITY_NORMAL);
	}

	public MassEmailSender getSenderWithPriority(int priority) {
		EmailSender sender = null;
		if (config != null && config.getString("type") != null){
			switch (config.getString("type")) {
				case "SendInBlue":
					try {
						sender = new SendInBlueSender(vertx, config);
					} catch (InvalidConfigurationException | URISyntaxException e) {
						log.error(e.getMessage(), e);
						vertx.close();
					}
				break;
				case "GoMail":
					try {
						sender = new GoMailSender(vertx, config);
					} catch (InvalidConfigurationException | URISyntaxException e) {
						log.error(e.getMessage(), e);
						vertx.close();
					}
				break;
				case "SMTP":
					try {
						sender = new SMTPSender(vertx, config);
					} catch (InvalidConfigurationException e) {
						log.error(e.getMessage(), e);
						vertx.close();
					}
					break;
			}

			if(config.containsKey("postgresql")){
				sender = new PostgresEmailSender(sender,vertx,moduleConfig, config, priority);
			}
		} else {
			sender = new SmtpSender(vertx);
		}
		return toMassEmailSender(sender);
	}

	/**
	 * Adapts any {@link EmailSender} to a {@link MassEmailSender}: senders that already
	 * support bulk sending (i.e. {@link PostgresEmailSender}) are returned as-is, others
	 * are wrapped in a {@link SimpleMassEmailSender} that loops over {@code sendEmail}.
	 */
	private MassEmailSender toMassEmailSender(EmailSender sender) {
		if (sender == null) {
			return null;
		}
		if (sender instanceof MassEmailSender) {
			return (MassEmailSender) sender;
		}
		if (sender instanceof SMTPSender) {
			return new SimpleMassEmailSender(sender, senderNames());
		}
		return new SimpleMassEmailSender(sender);
	}

	/**
	 * Noms d'ENT par hôte affichés en expéditeur ({@code emailConfig.senderNames}) : ceux du bloc
	 * {@code emailConfig} du module, sinon ceux de la configuration partagée.
	 */
	private JsonObject senderNames() {
		final Object own = config == null ? null : config.getValue("senderNames");
		if (own instanceof JsonObject) {
			return (JsonObject) own;
		}
		return sharedSenderNames != null ? sharedSenderNames : new JsonObject();
	}

}
