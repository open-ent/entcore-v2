package org.entcore.session;

import io.vertx.core.Future;
import io.vertx.core.Promise;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Regroupe les appels concurrents sur une même clé : tant qu'un traitement est en cours pour
 * une clé, les appels suivants reçoivent son résultat au lieu d'en lancer un autre. La clé est
 * libérée dès que le traitement aboutit ou échoue : l'appel suivant repart de zéro.
 *
 * <p>Sert à la restauration d'une session absente de la grille : chaque requête du navigateur
 * qui porte le même cookie la déclenchait. Le 20/12/2026, une seule session périmée a ainsi
 * lancé 139 reconstructions parallèles dans le graphe, chacune dans sa transaction, qui se
 * gênaient et expiraient — les connexions de tout l'ENT sont tombées cinq minutes.</p>
 */
final class SingleFlight<K, V> {

	private final Map<K, Future<V>> inFlight = new ConcurrentHashMap<>();

	/**
	 * Rend le traitement en cours pour {@code key}, ou lance {@code work} s'il n'y en a pas.
	 * {@code work} n'est jamais appelé deux fois en même temps pour une même clé.
	 */
	Future<V> run(K key, Supplier<Future<V>> work) {
		final Promise<V> promise = Promise.promise();
		final Future<V> future = promise.future();
		final Future<V> current = inFlight.putIfAbsent(key, future);
		if (current != null) {
			return current;
		}
		// La clé est libérée AVANT que les appelants ne soient servis : un appel lancé depuis
		// leur gestionnaire repart donc d'un traitement neuf. `remove(key, future)` ne retire
		// que l'entrée posée ici, jamais celle d'un traitement relancé depuis.
		Future<V> result;
		try {
			result = work.get();
		} catch (RuntimeException e) {
			result = Future.failedFuture(e);
		}
		if (result == null) {
			result = Future.failedFuture("SingleFlight: null future for " + key);
		}
		result.onComplete(ar -> {
			inFlight.remove(key, future);
			promise.handle(ar);
		});
		return future;
	}

	/** Nombre de traitements en cours, pour les tests et la supervision. */
	int inFlight() {
		return inFlight.size();
	}
}
