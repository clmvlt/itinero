# spring-org

API Spring Boot **100 % locale** : une fois les données téléchargées, elle ne dépend
d'**aucune API externe** à l'exécution. Elle réunit trois briques, en remplacement de
l'outil VROOM en ligne de commande.

| Brique | Techno | Rôle |
|---|---|---|
| **Routing** | GraphHopper (embarqué) | itinéraires routiers réels + matrices de temps |
| **Optimisation (VRP/TSP)** | Timefold | ordre de passage optimal de N points |
| **Géocodage** | Lucene + BAN + OSM | recherche / autocomplétion d'adresses, de voies, de communes et de points d'intérêt (`carrefour rennes`, `boulangerie`) |

Tout fonctionne à partir de fichiers locaux : un extrait OpenStreetMap de la France
(routing et points d'intérêt) et la Base Adresse Nationale (adresses).

---

## Prérequis

- **Java 21+** (Spring Boot 4 et Timefold 2 l'exigent).
- **Maven 3.9+**, ou le wrapper fourni (`./mvnw`, `mvnw.cmd`).
- **~16 Go de RAM** (graphe routier France entière) et **~15 Go de disque** (données + caches).

> Stack : Spring Boot 4.1, Timefold 2.8, GraphHopper 11, Lucene 9.12, springdoc 3.2.

---

## Lancer l'API

```bash
mvn spring-boot:run
```

L'API écoute sur **http://localhost:8080** et répond immédiatement.

Au **premier démarrage**, elle télécharge automatiquement les fichiers manquants puis
construit ses caches (graphe routier, index des adresses, index des points d'intérêt) — cela prend plusieurs minutes :

- `data/france-latest.osm.pbf` (~5 Go, Geofabrik)
- `data/adresses-france.csv.gz` (~900 Mo, Base Adresse Nationale)

Le chargement se fait **en arrière-plan**. Suivre l'avancement sur le tableau de bord
(`/`) ou via `GET /status`. Les démarrages suivants rechargent les caches et sont rapides.

> L'API démarre **même si une donnée manque** : la brique concernée se désactive,
> son `/status` renvoie `ready:false` et ses appels renvoient **503**.

Les données sont **mises à jour automatiquement** chaque dimanche à 8h (heure de Paris).

---

## Explorer l'API

- **Tableau de bord (état en direct)** : http://localhost:8080/
- **Swagger UI** : http://localhost:8080/swagger-ui.html
- **Spec OpenAPI (JSON)** : http://localhost:8080/v3/api-docs
- **Statut JSON** : http://localhost:8080/status (toujours 200, pour le tableau de bord)
- **Santé** : http://localhost:8080/actuator/health — 200 si routing et geocoding sont prêts, 503 sinon
  (`/actuator/health/liveness`, `/actuator/health/readiness` pour un superviseur)
- **Métriques Prometheus** : http://localhost:8080/actuator/prometheus

Les traitements lourds sont limités en parallèle (4 résolutions, 4 matrices par défaut) : au-delà, l'API
répond **429** avec un en-tête `Retry-After`.

La documentation OpenAPI est maintenue exhaustive : chaque endpoint et chaque champ y
est décrit avec des exemples. C'est la référence à jour de l'API.

---

## Endpoints

Contrat **v1** : toutes les routes métier sont préfixées par `/v1`. `/status`, `/actuator/*` et Swagger restent à
la racine. Changements depuis l'ancienne version (chemins, champs renommés) : [docs/migration-v1.md](docs/migration-v1.md).

### Routing
- `GET /v1/routing/status`
- `POST /v1/routing/route` — itinéraire **point à point** (`from`/`to`) **ou multi-points
  ordonné** (`points[]`, ≥ 2). Renvoie distance, durée et géométrie cumulées.
  ```json
  { "points": [
      {"lat": 48.1173, "lon": -1.6778},
      {"lat": 47.2184, "lon": -1.5536}
    ],
    "geometryFormat": "POINTS" }
  ```
  `geometryFormat` : `POINTS` (tableau `[lat,lon]`, défaut), `POLYLINE` (chaîne encodée
  compacte) ou `NONE`. `geometryPolyline` est toujours renseigné sauf en `NONE`.
- `POST /v1/routing/matrix` — matrices N×N des temps de trajet (`durationSeconds`) et des distances
  (`distanceMeters`).

### Optimisation de tournée
- `POST /v1/optimization/optimize` — ordre de passage optimal depuis/vers un dépôt commun.
  ```json
  {
    "depot": {"lat": 48.1173, "lon": -1.6778},
    "vehicleCount": 1,
    "visits": [
      {"id": "A", "name": "Client A", "lat": 47.2184, "lon": -1.5536},
      {"id": "B", "name": "Client B", "lat": 48.5734, "lon": 7.7521}
    ]
  }
  ```
  Réponse enrichie pour l'affichage : tournées ordonnées par véhicule, avec par segment
  distance/durée/géométrie, par arrêt les cumuls et heures d'arrivée/départ, et la
  **géométrie complète de la tournée** (`routes[].geometry` / `geometryPolyline`).
  `vehicleCapacity` omis = illimité ; `demand`/`serviceDurationSeconds` omis = 0.
- `POST /v1/optimization/dispatch` — **répartition automatique** de N points (ex : 100) en K tournées
  (`vehicleCount`, ex : 5) **équilibrées en durée**, chacune ordonnée et couvrant une zone
  géographique cohérente. Aucune capacité nécessaire : l'objectif du solveur est la somme des
  carrés des durées de tournée (réduit le temps global et l'écart entre chauffeurs).
  ```json
  {
    "depot": {"lat": 48.1173, "lon": -1.6778},
    "vehicleCount": 5,
    "maxSolvingSeconds": 20,
    "geometryFormat": "POLYLINE",
    "visits": [ {"id": "A", "lat": 48.12, "lon": -1.70}, {"id": "B", "lat": 48.09, "lon": -1.65} ]
  }
  ```
  `maxSolvingSeconds` (défaut 10 s, plafond 60 s) : la requête dure au moins ce temps, plus la
  matrice. Réponse : `routes[]` (une par véhicule, avec `durationSeconds`), `balance`
  (plus longue / plus courte / moyenne / écart), `usedVehicleCount`, `solvingBudgetSeconds`.
- **Missions appairées (`shipments`) — option des DEUX routes ci-dessus.** Quand une marchandise
  doit être **chargée à un endroit puis déposée à un autre**, il ne suffit pas de lister deux
  points : l'API doit garantir que les deux arrêts sont sur le **même véhicule** et que le
  **chargement passe avant l'enlèvement**. C'est ce que fait `shipments[]`, qui se mélange
  librement avec `visits[]` :
  ```json
  {
    "depot": {"lat": 48.1173, "lon": -1.6778},
    "shipments": [
      {
        "id": "M1", "name": "Palette Dupont",
        "pickup":   {"lat": 48.12, "lon": -1.70, "serviceDurationSeconds": 600},
        "delivery": {"lat": 47.22, "lon": -1.55, "timeWindowEnd": "2026-06-15T12:00:00"}
      }
    ],
    "visits": [ {"id": "A", "lat": 48.09, "lon": -1.65} ]
  }
  ```
  Chaque extrémité est un point complet (durée de service et fenêtre horaire **propres**). Une
  mission peut n'avoir qu'une extrémité : `pickup` absent = chargé au dépôt au départ (livraison
  classique), `delivery` absent = ramené au dépôt (collecte) ; aucun ordre n'est alors imposé.
  Dans la réponse, chaque arrêt porte `shipmentId` et `stopType` (`PICKUP`/`DELIVERY`), et
  `pairingViolations` compte les missions cassées (0 attendu). Si une extrémité n'est pas
  rattachable au réseau routier, la mission est écartée **en entier**
  (`skippedVisits[].reason = PAIRED_POINT_SKIPPED`). Sur `/optimize`, la présence de missions
  relève le temps de résolution (défaut 5 s au lieu de la terminaison globale d'1 s) : le solveur
  doit d'abord réparer la précédence avant d'optimiser. **Une requête sans `shipments` se comporte
  exactement comme avant.**

### Géocodage
- `GET /v1/geocoding/status`
- `GET /v1/geocoding/search?q=rue du bocage&limit=10` — voies (une par commune)
- `GET /v1/geocoding/search?q=12 bis rue du bocage rennes` — adresse précise
- `GET /v1/geocoding/search?q=rennes` — commune
- `GET /v1/geocoding/search?q=carrefour rennes` — point d'intérêt, par nom ou enseigne
- `GET /v1/geocoding/search?q=boulangerie&lat=48.11&lon=-1.68&types=poi` — par type, les plus proches d'abord

  Tolérant aux accents, apostrophes, abréviations (`st`, `bd`, `av`...), mots vides et fautes de frappe (`carefour`).
  Chaque résultat indique son `type` : `housenumber`, `street`, `municipality` ou `poi` ; `types` restreint la recherche.

---

## Configuration

Tout se règle dans `src/main/resources/application.yml`, surchargé par variables
d'environnement :

| Variable | Défaut | Rôle |
|---|---|---|
| `SERVER_PORT` | `8080` | port HTTP |
| `APP_AUTO_DOWNLOAD` | `true` | télécharger / mettre à jour les données automatiquement |
| `APP_UPDATE_CRON` | `0 0 8 * * SUN` | planning de mise à jour |
| `APP_DOWNLOAD_ATTEMPTS` | `5` | échecs consécutifs **sans progression** tolérés par fichier ; une coupure réseau est **reprise** là où elle s'est arrêtée (HTTP `Range`) au lieu de tout recommencer |
| `APP_DOWNLOAD_RETRY_DELAY` | `15` | attente (s) avant la 2ᵉ tentative, doublée ensuite |
| `APP_DOWNLOAD_STALL_TIMEOUT` | `180` | délai (s) sans le moindre octet reçu au-delà duquel le transfert est considéré bloqué |
| `APP_OSM_URL` | Geofabrik France | source du réseau routier et des points d'intérêt |
| `APP_BAN_URL` | BAN France | source des adresses |
| `APP_POI_ENABLED` | `true` | indexer les points d'intérêt du fichier OSM |
| `APP_POI_INDEX_DIR` | `data/poi-index` | dossier de l'index des points d'intérêt |
| `APP_POI_WORKER_THREADS` | `4` | threads de décodage du fichier OSM pendant son indexation |
| `APP_MAX_MATRIX_POINTS` | `300` | nombre maximal de points d'une matrice (dépôt compris pour l'optimisation ; au-delà : 400) |
| `APP_MATRIX_THREADS` | `0` | threads du pool dédié aux matrices (0 = nombre de cœurs) |
| `APP_UNIMPROVED_SPENT_LIMIT` | `300ms` | arrêt anticipé de `/optimize` sans amélioration pendant ce délai |
| `APP_GEOCODING_CACHE_MAX_RESULTS` | `100000` | cache des réponses de recherche (nombre total de résultats gardés, ~30 Mo ; 0 = sans cache) |
| `APP_DISPATCH_SOLVING_SECONDS` | `10` | temps de résolution par défaut de `/dispatch` |
| `APP_DISPATCH_MAX_SOLVING_SECONDS` | `60` | plafond du temps de résolution de `/dispatch` |
| `APP_SHIPMENTS_SOLVING_SECONDS` | `5` | temps de résolution de `/optimize` **quand la requête contient des missions appairées** |
| `APP_SHIPMENTS_MAX_SOLVING_SECONDS` | `60` | plafond correspondant |
| `timefold.solver.termination.spent-limit` | `1s` | temps alloué au solveur pour `/optimize` sans mission |

Lancer sans données (tests / CI) : `APP_AUTO_DOWNLOAD=false`.

---

## Tests et intégration continue

```bash
./mvnw verify    # tests + controle de format (spotless) + rapport de couverture target/site/jacoco/
./mvnw spotless:apply   # corrige imports inutiles / ordre des imports / espaces de fin de ligne
```

- Les tests n'ont besoin d'aucune donnée ni d'aucun réseau externe : graphe sur une grille OSM synthétique, mini
  fichier BAN, serveurs HTTP simulés ; un test charge le contexte complet et vérifie que `/v3/api-docs` expose les
  schémas et chemins clés.
- Deux familles sont exclues par défaut car elles utilisent les vraies données de `data/` (seulement lues, index
  construits dans `target/`) :
  - mesures de performance : `./mvnw test -Dtest.excludedGroups= -Dgroups=benchmark -Dtest=PerformanceBenchmarkTest` ;
  - pertinence du geocoding (~100 requêtes, taux de réussite minimal, rates affichés ; ~12 min au premier lancement) :
    `./mvnw test -Dtest.excludedGroups= -Dgroups=relevance -Dtest=GeocodingRelevanceTest`.
- GitHub Actions (`.github/workflows/ci.yml`) : `./mvnw verify` sous JDK 21 et recherche de secrets dans tout
  l'historique (gitleaks). Dependabot (`.github/dependabot.yml`) propose chaque semaine les mises à jour Maven et
  Actions.

---

## Données

Voir [`data/README.md`](data/README.md). Les fichiers volumineux (`.pbf`, CSV, caches)
ne sont **pas versionnés** (cf. `.gitignore`). Mise à jour manuelle des routes :
remplacer le `.pbf`, supprimer `data/graph-cache/`, relancer.

---

## Déploiement

Un script `deploy/deploy.py` build le jar, l'envoie par SFTP sur le serveur et redémarre
le service systemd.

```bash
pip install -r deploy/requirements.txt
cp deploy/.env.example deploy/.env   # puis renseigner DEPLOY_PASSWORD
python deploy/deploy.py
```

La configuration (hôte, identifiants, chemin distant, service) se met dans `deploy/.env`,
qui n'est **pas versionné**. Toutes ses variables `APP_*`, `SERVER_*`, `SPRING_*`, `LOGGING_*`, `MANAGEMENT_*`
et `JAVA_TOOL_OPTIONS` (dont le webhook Discord `APP_DISCORD_WEBHOOK`) sont envoyées au serveur dans `api.env`, lu par
le service systemd. Les tests sont lancés avant le build ; après le redémarrage, le script attend que `/status`
réponde et remet le jar précédent sinon. Options : `--no-build`, `--skip-tests`, `--no-restart`, `--dry-run`.

---

## Architecture en bref

- L'**optimisation s'appuie sur le routing** (matrice de temps réels). Si le routing est
  indisponible, `/optimize` renvoie 503.
- GraphHopper Core n'a pas d'API matrice : elle est calculée sur le graphe (un rattachement
  par point, un graphe de requête commun, un calcul *Contraction Hierarchies* par case, en parallèle).
- Configuration validée au démarrage : une valeur hors bornes (ex. `APP_MAX_MATRIX_POINTS=1`)
  empêche l'application de démarrer, avec un message nommant la clé.
- Le chargement lourd (graphe, index) est **asynchrone** : le serveur répond tout de suite
  et publie son avancement dans `/status`.
- Erreurs au format RFC 7807 (`application/problem+json`) : indisponibilité → 503,
  validation → 400, point sans route (en mer...) → 422.

Détails complets d'architecture et pièges connus : voir [`CLAUDE.md`](CLAUDE.md).
