package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.ConcurrencyLimiter;
import bzh.stackbzh.org.routing.dto.Coordinate;
import bzh.stackbzh.org.routing.dto.GeometryFormat;
import bzh.stackbzh.org.routing.dto.MatrixRequest;
import bzh.stackbzh.org.routing.dto.MatrixResponse;
import bzh.stackbzh.org.routing.dto.RouteRequest;
import bzh.stackbzh.org.routing.dto.RouteResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/routing")
@Tag(name = "Routing", description = """
        Calcul d'itineraires et de matrices de temps via GraphHopper embarque \
        (extrait OpenStreetMap de la France). Necessite que le graphe routier soit charge \
        (voir GET /v1/routing/status). Sinon : 503.""")
public class RoutingController {

    private final RoutingEngine engine;
    private final MatrixService matrixService;
    private final ConcurrencyLimiter matrixLimiter;

    @Autowired
    public RoutingController(RoutingEngine engine, MatrixService matrixService, RoutingProperties properties) {
        this(engine, matrixService, properties.maxConcurrentMatrices());
    }

    public RoutingController(RoutingEngine engine, MatrixService matrixService, int maxConcurrentMatrices) {
        this.engine = engine;
        this.matrixService = matrixService;
        this.matrixLimiter = new ConcurrencyLimiter("calcul(s) de matrice", maxConcurrentMatrices);
    }

    @GetMapping("/status")
    @Operation(summary = "Etat du moteur de routing",
            description = "Indique si le graphe routier est charge (`ready=true`) et le profil utilise (`car`). "
                    + "A interroger avant tout appel de routing : si `ready=false`, les autres endpoints renvoient 503.")
    @ApiResponse(responseCode = "200", description = "Etat retourne",
            content = @Content(schema = @Schema(example = "{\"ready\": true, \"profile\": \"car\"}")))
    public Map<String, Object> status() {
        return Map.of("ready", engine.isReady(), "profile", engine.profileName());
    }

    @PostMapping("/route")
    @Operation(summary = "Itineraire point a point ou multi-points ordonne",
            description = """
                    Calcule un itineraire routier. Deux modes (cf. corps de requete) :

                    - **point a point** : fournir `from` et `to` ;
                    - **multi-points ordonne** : fournir `points` (>= 2 elements). L'itineraire passe \
                    par tous les points DANS L'ORDRE FOURNI (aucune reoptimisation : pour reordonner, \
                    utiliser POST /v1/optimization/optimize). Chaque paire consecutive est routee, puis les \
                    troncons sont concatenes en une trace continue (sans point en double aux jonctions).

                    Retour : `distanceMeters` et `durationSeconds` cumules sur tout le parcours, plus la \
                    geometrie. `geometry` (liste [lat,lon]) est renseigne si `geometryFormat=POINTS` ; \
                    `geometryPolyline` (encodage Google/OSRM, precision 5, ordre lat/lon) est renseigne \
                    pour POINTS comme POLYLINE (null seulement si NONE).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Itineraire calcule"),
            @ApiResponse(responseCode = "400", description = "Corps invalide : ni (`from`+`to`) ni `points` (>= 2) fournis, "
                    + "ou coordonnees hors bornes WGS84", content = @Content),
            @ApiResponse(responseCode = "422", description = "Un point est hors du reseau routier (en mer, hors zone "
                    + "couverte), ou deux points ne sont relies par aucune route : la reponse le designe",
                    content = @Content),
            @ApiResponse(responseCode = "503", description = "Moteur de routing indisponible (graphe non charge)", content = @Content)
    })
    public RouteResponse route(@Valid @RequestBody RouteRequest request) {
        GeometryFormat format = request.resolvedGeometryFormat();
        RoutingEngine.Leg route = engine.routeThrough(toLatLon(request.waypoints()));
        double[][] points = format == GeometryFormat.POINTS ? route.geometry() : null;
        String polyline = format == GeometryFormat.NONE ? null : GeometryEncoder.encodePolyline(route.geometry());
        return new RouteResponse(route.distanceMeters(), route.durationSeconds(), format, points, polyline);
    }

    private static List<double[]> toLatLon(List<Coordinate> coordinates) {
        return coordinates.stream().map(c -> new double[]{c.lat(), c.lon()}).toList();
    }

    @PostMapping("/matrix")
    @Operation(summary = "Matrices des temps de trajet et des distances",
            description = """
                    Calcule les matrices NxN des temps de trajet (secondes) et des distances routieres (metres) \
                    entre tous les points fournis. `durationSeconds[i][j]` = temps pour aller du point i au point j, \
                    `distanceMeters[i][j]` = distance du meme itineraire (asymetriques possibles a cause des sens \
                    uniques ; la diagonale vaut 0). Les distances viennent du meme calcul : aucun cout supplementaire.
                    Utilise en amont d'une optimisation. Cout : N*N routages (rapide grace aux Contraction Hierarchies). \
                    Le nombre de points est plafonne par `app.routing.max-matrix-points` (defaut 300) : au-dela, 400. \n                    Chaque point est rattache UNE fois au reseau, puis les N x N trajets sont calcules en parallele. \
                    Au plus `app.routing.max-concurrent-matrices` (defaut 4) matrices sont calculees en meme temps : \
                    au-dela, **429** immediat avec un en-tete `Retry-After` (secondes) — reessayer plus tard.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Matrice calculee"),
            @ApiResponse(responseCode = "400", description = "Liste de points vide ou invalide (coordonnees hors bornes "
                    + "WGS84), ou plus de points que le plafond configure", content = @Content),
            @ApiResponse(responseCode = "422", description = "Un point est hors du reseau routier (en mer, hors zone "
                    + "couverte), ou deux points ne sont relies par aucune route : la reponse le designe",
                    content = @Content),
            @ApiResponse(responseCode = "429", description = "Trop de matrices calculees simultanement "
                    + "(`app.routing.max-concurrent-matrices`) : reessayer apres le delai de l'en-tete `Retry-After`",
                    content = @Content),
            @ApiResponse(responseCode = "503", description = "Moteur de routing indisponible", content = @Content)
    })
    public MatrixResponse matrix(@Valid @RequestBody MatrixRequest request) {
        try (ConcurrencyLimiter.Permit permit = matrixLimiter.acquire()) {
            List<double[]> points = toLatLon(request.points());
            MatrixService.Matrix matrix = matrixService.matrix(points);
            return new MatrixResponse(points.size(), matrix.durations(), matrix.distances());
        }
    }
}
