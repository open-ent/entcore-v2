# Entcore v2 — noyau d'Open ENT

* Licence : [AGPL v3](http://www.gnu.org/licenses/agpl.txt) — Copyright Edifice (voir [LICENSE](LICENSE), [NOTICE](NOTICE))
* Financeur(s) : Edifice, PASS Technologie
* Développeur(s) : Edifice (noyau d'origine), Pass-Tech (évolutions Open ENT)
* Description : entcore est le noyau modulaire d'[ENT](https://fr.wikipedia.org/wiki/Espace_num%C3%A9rique_de_travail)
  sur lequel repose [Open ENT](https://github.com/open-ent). Il convient aussi bien au premier qu'au second degré.

Ce dépôt est le fork Open ENT de [edificeio/entcore](https://github.com/edificeio/entcore).
Les versions publiées par Open ENT portent le suffixe `-patched` (par exemple `6.16.14-patched`) :
elles reprennent une version d'Edifice et y ajoutent les correctifs et fonctionnalités d'Open ENT.

## Branches

| Branche | Version (`revision` du pom) | Rôle |
|---|---|---|
| `6.16.14-patched-dev` | `6.16.14-patched` | Branche active, version servie en production. JDK 25 ; bibliothèques `entcore-libs` réintégrées sous `libs/`. |
| `6.16.10-patched-dev` | `6.16.10-patched` | Ligne 6.16 précédente (JDK 21). |
| `6.14.9-patched-dev` | `6.14.9-patched` | Ligne 6.14 (JDK 21). |
| `master` | `6.14.14` | Branche par défaut, alignée sur l'amont Edifice. |
| `dev` | `6.14-SNAPSHOT` | Ancienne branche de développement, inactive. |
| `feature/*`, `fix/*` | — | Branches de travail, fusionnées dans la branche `-patched-dev` concernée. |

## Modules

Le réacteur Maven regroupe : `admin`, `app-registry`, `archive`, `audience`, `auth`, `cas`,
`communication`, `conversation`, `directory`, `feeder`, `infra`, `interoperability`, `portal`,
`timeline`, `workspace` et `tests` (plus `libs` à partir de 6.16.14-patched).

## Construire

Le script `build.sh` construit le front et le back dans des conteneurs Docker :

```shell
./build.sh init clean install   # front + back
./build.sh buildBackend         # back seul
./build.sh test                 # tests unitaires
./build.sh itTests              # tests d'intégration
```

Les options `--no-docker` (outils installés sur la machine) et `--module=<nom>` (un seul module)
réduisent le périmètre.

## Publier

Le workflow [Build & Publish](.github/workflows/build-and-publish.yml) se déclenche à chaque push
sur une branche `*-patched` ou `*-patched-dev`, ainsi qu'à la demande. Il publie les artefacts sur
GitHub Packages et les fat JARs sur le Nexus Open ENT, en **écrasant** ceux de la même version.

* Une version se publie en poussant le tag correspondant à la `revision` du pom, sans préfixe `v`
  (`6.16.14-patched`). Sur 6.16.14-patched-dev, le workflow refuse un tag qui ne correspond pas
  au pom.
* Un commit qui ne change ni le code ni le build (documentation, README) porte `[skip ci]` dans son
  message, pour ne pas republier les JARs.

## Tests de charge

Les tests de charge sont exécutés par un conteneur k6, paramétré par les variables d'environnement
passées au conteneur `load-tester` :

- `ROOT_URL` : URL de l'ENT à appeler
- `DURATION` : durée du test
- `VUS` : nombre d'utilisateurs simultanés
- `NB_USERS` : nombre d'utilisateurs dont les publications servent de jeu de test
- `DATA_SCHOOL_NAME` : nom de l'école à créer
- `DATA_ROOT_PATH` : chemin absolu vers les jeux de test (à ne pas modifier)

Pour ajouter un test, créer un fichier JS dans
`tests/src/test/js/stresstest/scenarios/impacted-module/my-scenario.js`, puis le lancer :

```shell
docker compose run --rm load-tester run file:///home/k6/src/scenarios/impacted-module/my-scenario.js
```

## Contributeurs

entcore est développé depuis 2013 par les équipes d'**Edifice** (anciennement Open Digital Education
et WebServices pour l'Éducation), avec des contributions de **CGI**, d'**Atos** et de nombreux
partenaires. Le fork Open ENT est maintenu par **Pass-Tech**.

Merci aux 95 personnes qui ont contribué au code, par ordre alphabétique :

Agnès Lapeyronnie · Alex Delaveau · Alexandre Hascour · Alice Draillard · Amnay Mokhtari · Anthony Lugan · Anthony Ly · Arnaud Léonard · Aymeric Devriesere · Bassam El Khoury · Bastien Benard · Benjamin Perez · Camille Triat · Camille Wintz · Carole Hermouet · Cédric Torcq · Célia Couiller · Christophe Julien · Clément Creusat · Cyril Moralès · Cyril Verdier · Damien Boissin · Damien Romito Castro · Darya Talanina · David Breyton · David Caudeli · Diane Wakim · Duy-Minh Tran · Enzo · Evane Abner · Fabien Daveine · Flavien Martineau · Gaël Francillette · Gaëtan Rouzies · Grégory Boes · Henri Anaba · Hippolyte Léger · Jean-Christophe Benoit · Jean-Marc Lemaitre · Jeanne du Cray · Jérémy Robertou · Jinhda Douang · Julien Elbaz · Junior Bernard · Justine Muller · Kebir Allade · Lauren Ceccotti · Laurent Potou · Loïc Signoret · Louis Vinet · Lucas Miallet · Lucien Devars du Mayne · Marie Laporte · Marius Estaque · Matthieu Crtd · Matthieu Vogel · Mattox0 · Moustapha Hennawi · Nabil Mansouri · Nikolaï Amosse · Olivier Vigneau · Pascal Saussier · Peter Bannier · Pierre-Benoît Joubert · Quentin Périé · Quentin Picard · Quentin Rollin · Rafik Djedjig · Rémi Landais · Rhita Rahni · Richard Bunel · Romain Gentet · Romuald Coulaud · S. Grenet · Samuel Jollois · Sébastien Dauvergne · Simon Basset · Simon Chaval · Simon Ledunois · Sinthujan Sivanathan · Sofiane Bernoussi-Hazim · Tess Defoucaud · Théo Vogel · Thibaut Fabre · Thomas Coleno · Thomas Escorne · Valentin Mourot · Valentin Peiro · Valentin Vic · Vincent Armentier · Vincent Billard · Vincent Mouge · Yannis Nadreau · Zakaria Bani · Zakaria Kourrida

La liste est tirée de l'historique git (`git shortlog -sn --no-merges`), identités en double
regroupées et comptes automatiques (CI, Renovate) exclus. Pour y figurer, il suffit de contribuer :
les demandes de fusion sont les bienvenues.
