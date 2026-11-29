package bzh.stackbzh.org;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Le contexte complet demarre sans donnees, et le contrat OpenAPI est genere : c'est la verification « /v3/api-docs
 * repond 200 avec les schemas cles » de CLAUDE.md, automatisee. Aucun telechargement (auto-download coupe), chemins
 * inexistants sous {@code target/} : les moteurs se desactivent, comme sur un poste sans {@code data/}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.data.auto-download=false",
        "app.data.update-on-start=false",
        "app.routing.osm-file=target/context-test/nope.osm.pbf",
        "app.routing.graph-cache=target/context-test/graph",
        "app.geocoding.ban-file=target/context-test/nope.csv.gz",
        "app.geocoding.index-dir=target/context-test/index",
        "app.geocoding.poi.index-dir=target/context-test/poi",
        "app.notifications.discord-webhook-url="
})
class ApplicationContextTest {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Value("${local.server.port}")
    private int port;

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void openApiContractIsGeneratedWithItsKeySchemasAndPaths() throws Exception {
        HttpResponse<String> docs = get("/v3/api-docs");
        assertEquals(200, docs.statusCode());
        String body = docs.body();
        for (String schema : List.of("OptimizeRequest", "OptimizeResponse", "DispatchRequest", "DispatchResponse",
                "RouteDto", "StopDto", "LegDto", "SkippedVisitDto", "ShipmentDto", "VisitDto", "RouteRequest",
                "MatrixRequest", "TimeWindowStatus", "SkipReason", "StopType", "ComponentState", "DataUpdateState")) {
            assertTrue(body.contains("\"" + schema + "\""), "schema absent de l'OpenAPI : " + schema);
        }
        for (String path : List.of("/v1/optimization/optimize", "/v1/optimization/dispatch", "/v1/routing/route",
                "/v1/routing/matrix", "/v1/geocoding/search", "/status")) {
            assertTrue(body.contains("\"" + path + "\""), "chemin absent de l'OpenAPI : " + path);
        }
    }

    @Test
    void swaggerUiAndStatusAnswerWithoutData() throws Exception {
        assertEquals(200, get("/swagger-ui/index.html").statusCode());
        HttpResponse<String> status = get("/status");
        assertEquals(200, status.statusCode(), "/status repond toujours 200");
        assertTrue(status.body().contains("\"dataUpdate\""), status.body());
    }
}
