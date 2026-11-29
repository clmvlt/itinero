# Migration vers l'API v1

La v1 casse volontairement la compatibilité pour harmoniser le contrat. **Aucun ancien chemin ni ancien champ
n'est conservé** : un client v0 non migré reçoit des 404 (chemins) ou ignore des champs absents. Cette note liste
tout ce qu'un client (front, script, autre service) doit changer.

La référence reste la spec OpenAPI : `GET /v3/api-docs` (Swagger UI : `/swagger-ui.html`).

## 1. Chemins

Toutes les routes métier passent sous `/v1`. Rien d'autre ne bouge.

| Avant (v0) | Après (v1) |
|---|---|
| `GET /routing/status` | `GET /v1/routing/status` |
| `POST /routing/route` | `POST /v1/routing/route` |
| `POST /routing/matrix` | `POST /v1/routing/matrix` |
| `POST /optimization/optimize` | `POST /v1/optimization/optimize` |
| `POST /optimization/dispatch` | `POST /v1/optimization/dispatch` |
| `GET /geocoding/status` | `GET /v1/geocoding/status` |
| `GET /geocoding/search` | `GET /v1/geocoding/search` |

Inchangés, à la racine : `/` (tableau de bord), `/status`, `/actuator/*`, `/swagger-ui.html`, `/v3/api-docs`.

## 2. `POST /v1/routing/matrix`

| Avant | Après |
|---|---|
| `durationsSeconds` | **`durationSeconds`** (même contenu : `long[N][N]`, secondes) |
| — | **`distanceMeters`** (nouveau : `double[N][N]`, mètres au décimètre près, même itinéraire que la durée) |

## 3. `POST /v1/routing/route`

`geometryFormat` est renvoyé comme enum (`POINTS` / `POLYLINE` / `NONE`). Côté JSON, la valeur ne change pas
(c'était déjà la chaîne du nom), seul le schéma OpenAPI est typé.

## 4. `POST /v1/optimization/optimize` et `/dispatch`

### Requête

| Avant | Après |
|---|---|
| `includeGeometry` (`/optimize`, déprécié) | **supprimé** : utiliser `geometryFormat` (`true` → `POINTS`, `false` → `NONE`) |

### Réponse (racine)

| Avant | Après |
|---|---|
| `solvingTimeSeconds` | **`solvingBudgetSeconds`** : même valeur (budget alloué ; `null` sur `/optimize` = terminaison globale 1 s) |
| — | **`solvingDurationMillis`** (nouveau) : temps de résolution réellement mesuré, en ms |
| — | **`capacityViolations`** (nouveau) : nombre de tournées dont `totalDemand` > `vehicleCapacity` (0 attendu). Compte aussi dans `feasible`. |

### Arrêts (`routes[].stops[]`) et points écartés (`skippedVisits[]`)

| Avant | Après |
|---|---|
| `visitId` | **`id`** (même nom qu'en requête) |
| `timeWindowStatus` (chaîne) | enum **`TimeWindowStatus`** : `OK` / `LATE` / `WAITING_TOO_LONG` (valeurs JSON inchangées) |
| `stopType` (chaîne) | enum **`StopType`** : `PICKUP` / `DELIVERY` / `null` (valeurs JSON inchangées) |
| `reason` (chaîne, `skippedVisits`) | enum **`SkipReason`** : `UNROUTABLE` / `TOO_FAR` / `PAIRED_POINT_SKIPPED` (valeurs JSON inchangées) |

### Segments (`legFromPrevious`, `returnLeg`)

`geometryPolyline` suit désormais la **même règle partout** que `/route` et la trace de tournée : rempli pour
`POINTS` **et** `POLYLINE`, `null` seulement pour `NONE`. Avant, il n'était rempli qu'en `POLYLINE`.

## 5. `GET /status`

| Champ | Changement |
|---|---|
| `version` | nouveau : version de l'API (ex. `0.5.0`) |
| `jvm.pid` | **supprimé** |
| `data[].path` | nom de fichier seul (plus de chemin absolu) |
| `components[].state` | enum `ComponentState` (valeurs inchangées) |
| `dataUpdate.last.state` | enum `DataUpdateState` (valeurs inchangées) |
| `status` | `DEGRADED` aussi quand routing ou geocoding est `DISABLED` (avant : `UP`) |

## 6. Nouveaux codes de réponse

- **429** sur `/v1/routing/matrix`, `/v1/optimization/optimize` et `/v1/optimization/dispatch` quand trop de
  calculs lourds tournent en même temps (4 par défaut). En-tête `Retry-After` en secondes : réessayer après ce délai.
- **422** (déjà présent) : point sans route.

## 7. Liste de contrôle pour un front

1. Préfixer toutes les URL métier par `/v1`.
2. Remplacer `stops[].visitId` et `skippedVisits[].visitId` par `.id`.
3. Remplacer `durationsSeconds` par `durationSeconds` (matrice).
4. Remplacer `solvingTimeSeconds` par `solvingBudgetSeconds` ; afficher éventuellement `solvingDurationMillis`.
5. Retirer `includeGeometry` des requêtes `/optimize` (utiliser `geometryFormat`).
6. Gérer le 429 (attendre `Retry-After` puis réessayer).
7. Vérifier `capacityViolations` à côté de `timeWindowViolations` et `pairingViolations` si des capacités sont utilisées.

## 8. Au premier déploiement

- **Java 21** sur le serveur (Spring Boot 4.1, Timefold 2.8).
- L'index de recherche change de format (texte Unicode : `ß`, `ø`, `ł`... ne coupent plus les mots) : au premier
  démarrage, les index d'adresses puis de points d'intérêt sont **reconstruits** (~7 min + ~5 min). Pendant ce temps,
  `/v1/geocoding/search` répond 503 ; le routing et l'optimisation ne sont pas concernés.
- `max-matrix-points` vaut désormais 300 par défaut (`APP_MAX_MATRIX_POINTS` pour le relever).
