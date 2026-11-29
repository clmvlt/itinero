package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.geocoding.dto.AddressResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/v1/geocoding")
@Tag(name = "Geocoding", description = """
        Recherche / autocompletion d'adresses (Base Adresse Nationale), de voies, de communes et de points \
        d'interet (OpenStreetMap : commerces, services publics, gares, sites touristiques...) via des index Lucene \
        locaux. Tolerant aux accents, aux apostrophes, aux abreviations (`st`, `bd`, `av`...), aux mots vides et aux \
        fautes de frappe ; le dernier mot saisi est complete pour l'autocompletion. Necessite l'index des adresses \
        charge (voir GET /v1/geocoding/status), sinon 503. Les points d'interet sont facultatifs : tant que leur index \
        n'est pas charge, la recherche fonctionne sans eux.""")
public class GeocodingController {

    private static final int MAX_LIMIT = 50;
    /** Une adresse complete tient en une centaine de caracteres : au-dela, c'est une erreur ou un abus. */
    static final int MAX_QUERY_LENGTH = 200;

    private final AddressSearchService service;

    public GeocodingController(AddressSearchService service) {
        this.service = service;
    }

    @Schema(description = "Etat des index de recherche.")
    public record GeocodingStatus(
            @Schema(description = "true si l'index des adresses est charge. Si false, `/search` renvoie 503.",
                    example = "true") boolean ready,
            @Schema(description = "true si l'index des points d'interet est charge. Si false, `/search` repond quand "
                    + "meme, mais sans resultats de type `poi` (index en construction apres le demarrage ou une mise a "
                    + "jour, fichier OSM absent, ou fonction desactivee).", example = "true") boolean poiReady,
            @Schema(description = "Nombre d'adresses numerotees indexees (-1 si l'index n'est pas charge).",
                    example = "26098608") long addressCount,
            @Schema(description = "Nombre de points d'interet indexes.", example = "1250000") long poiCount) {
    }

    @GetMapping("/status")
    @Operation(summary = "Etat des index de recherche",
            description = "Indique si l'index des adresses (`ready`) et celui des points d'interet (`poiReady`) sont "
                    + "charges, et leur taille. Seul `ready=false` provoque des 503 sur `/search`.")
    @ApiResponse(responseCode = "200", description = "Etat retourne")
    public GeocodingStatus status() {
        return new GeocodingStatus(service.isReady(), service.isPoiReady(), service.documentCount(), service.poiCount());
    }

    @GetMapping("/search")
    @Operation(summary = "Rechercher une adresse, une voie, une commune ou un point d'interet",
            description = """
                    Recherche plein texte avec autocompletion. Renvoie les resultats les plus pertinents \
                    (tries par score decroissant), avec leurs coordonnees GPS. Tous les types sont melanges par \
                    defaut ; `types` restreint la recherche.

                    **Nature des resultats** (`type`) :
                    - `housenumber` : adresse precise. Uniquement si la requete contient un numero de voie, en tete \
                    (`12 bis rue du bocage`) ou en fin (`rue du bocage 12`), et que ce numero existe. Un numero compte \
                    de 1 a 4 chiffres, avec une lettre ou un indice eventuels ; un code postal n'en est pas un. Une \
                    voie dont le nom contient des nombres reste trouvable (`rue du 8 mai 1945`).
                    - `street` : voie, une entree par rue distincte (commune + code postal), sans numero. Si le numero \
                    demande n'existe pas, la voie est proposee a la place.
                    - `municipality` : commune, une entree par commune meme si elle a plusieurs codes postaux. `35000` \
                    ou `rennes` la trouvent.
                    - `poi` : point d'interet OpenStreetMap, avec `name`, `category`, `categoryLabel`, `brand`. \
                    Cherchable par nom (`tour eiffel`), enseigne (`carrefour`), type (`boulangerie`, `pharmacie`, \
                    `essence`), le tout combinable avec une commune (`carrefour rennes`) grace au rattachement de chaque \
                    POI a la commune de la voie la plus proche. Seuls les objets qui ont un nom ou une enseigne sont \
                    connus : une boulangerie anonyme dans OpenStreetMap n'est pas trouvable.

                    **Ecriture tolerante** — casse, accents, ligatures, apostrophes et tirets sont ignores ; les mots \
                    vides (`de`, `la`, `du`...) ne sont pas exiges ; les abreviations `st`, `ste`, `av`, `bd`, `pl`, \
                    `rte`, `che`, `imp`, `dr`, `gal`, `mal`, `pdt`, `hop`... valent le mot complet ; les pluriels simples \
                    sont ignores. Le dernier mot est complete (`rue de la paix ren`) des sa 2e lettre : une lettre seule                     tapee apres d'autres mots (`rue de la paix r`) est ignoree, elle ne filtrerait rien.

                    **Fautes de frappe** — si un mot est tres rare dans l'index, ses voisins orthographiques sont aussi \
                    cherches (`carefour` trouve `Carrefour`), classes apres les correspondances exactes. Si rien n'est \
                    trouve, la recherche se relache progressivement : sans le numero, puis avec correction de tous les \
                    mots de 4 lettres ou plus, puis en tolerant un mot manquant.

                    **Classement** — un nom entierement couvert par la requete passe devant une correspondance partielle \
                    (`carrefour` : l'enseigne avant `Rue du Carrefour` ; `rue du bocage` : `Rue du Bocage` avant `Rue du \
                    Parc du Bocage`).

                    **Biais de proximite (optionnel)** — si `lat` et `lon` sont fournis, les resultats proches sont \
                    favorises et chaque resultat expose `distanceMeters`. Exception : les communes ne sont pas penalisees \
                    par la distance (chercher `paris` depuis Rennes doit trouver Paris). Sans position, le classement est \
                    purement textuel et `distanceMeters` vaut `null`. Indispensable pour les recherches generiques \
                    (`boulangerie`, `carrefour`) : sans position, les resultats peuvent etre n'importe ou en France.

                    **Effets de bord** : aucun (lecture seule). Une erreur d'index renvoie 500.

                    **Performance** — une requete identique (meme texte a la casse pres, memes `limit`, `lat`, `lon`,                     `types`) est servie depuis un cache en memoire (`app.geocoding.cache-max-results`), vide a chaque                     mise a jour de l'index : la reponse est exactement celle d'un calcul complet.

                    Exemples :
                    - `q=rennes` -> la commune de Rennes en tete
                    - `q=rue du bocage&lat=48.11&lon=-1.68` -> les rues du Bocage les plus proches d'abord
                    - `q=12 bis rue de la paix ren` -> adresse precise, dernier mot en cours de saisie
                    - `q=carrefour rennes` -> les magasins Carrefour de Rennes
                    - `q=boulangerie&lat=48.11&lon=-1.68&types=poi` -> les boulangeries les plus proches""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Liste de resultats, triee par pertinence (peut etre vide ; "
                    + "`q` sans aucun mot exploitable donne une liste vide)"),
            @ApiResponse(responseCode = "400", description = "Parametres invalides : `q` absent, `lat` sans `lon`, "
                    + "coordonnees hors bornes, `limit`/`lat`/`lon` non numeriques, valeur de `types` inconnue",
                    content = @Content),
            @ApiResponse(responseCode = "503", description = "Index des adresses indisponible (en construction ou "
                    + "fichier BAN manquant)", content = @Content)
    })
    public List<AddressResult> search(
            @Parameter(description = "Texte recherche : adresse, rue, commune, code postal, nom de lieu, enseigne, type "
                    + "de commerce. L'autocompletion s'applique au dernier mot. " + MAX_QUERY_LENGTH + " caracteres "
                    + "au plus (400 au-dela) ; seuls les 12 premiers mots, et les 40 premieres lettres de chacun, "
                    + "sont pris en compte.",
                    example = "carrefour rennes", required = true)
            @RequestParam("q") String query,
            @Parameter(description = "Nombre maximum de resultats. Ramene silencieusement dans l'intervalle 1 a "
                    + MAX_LIMIT + ".", example = "10")
            @RequestParam(value = "limit", defaultValue = "10") int limit,
            @Parameter(description = "Latitude WGS84 de la position de reference (optionnel). Si fournie, `lon` doit l'etre aussi.",
                    example = "48.1147")
            @RequestParam(value = "lat", required = false) Double lat,
            @Parameter(description = "Longitude WGS84 de la position de reference (optionnel). Si fournie, `lat` doit l'etre aussi.",
                    example = "-1.6794")
            @RequestParam(value = "lon", required = false) Double lon,
            @Parameter(description = "Types de resultats acceptes, separes par des virgules : `housenumber`, `street`, "
                    + "`municipality`, `poi`. Absent = tous. Ex : `types=poi` pour ne chercher que des lieux, "
                    + "`types=housenumber,street` pour retrouver un comportement purement postal.",
                    example = "poi,street")
            @RequestParam(value = "types", required = false) List<String> types) {
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new InvalidRequestException("Parametre q trop long : " + query.length() + " caracteres (maximum "
                    + MAX_QUERY_LENGTH + ").");
        }
        if ((lat == null) != (lon == null)) {
            throw new InvalidRequestException("Pour un biais de proximite, fournir lat ET lon (ou aucun des deux).");
        }
        if (lat != null && (!Double.isFinite(lat) || !Double.isFinite(lon)
                || lat < -90 || lat > 90 || lon < -180 || lon > 180)) {
            throw new InvalidRequestException("Position invalide : lat doit etre dans [-90,90] et lon dans [-180,180].");
        }
        int safeLimit = Math.max(1, Math.min(limit, MAX_LIMIT));
        return service.search(query, safeLimit, lat, lon, GeoKind.parseAll(types));
    }
}
