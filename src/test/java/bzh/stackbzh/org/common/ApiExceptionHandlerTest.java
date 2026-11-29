package bzh.stackbzh.org.common;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.geocoding.GeocodingController;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.routing.MatrixService;
import bzh.stackbzh.org.routing.RoutingController;
import bzh.stackbzh.org.routing.RoutingEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Le code HTTP dit a qui revient le probleme : client (4xx, sans alerte) ou serveur (5xx, signale sur Discord). */
class ApiExceptionHandlerTest {

    private static final String ROUTE = "{\"from\":{\"lat\":48.1,\"lon\":-1.6},\"to\":{\"lat\":47.0,\"lon\":-6.0}}";

    private final AddressSearchService search = mock(AddressSearchService.class);
    private final RoutingEngine engine = mock(RoutingEngine.class);
    private final DiscordNotifier notifier = mock(DiscordNotifier.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders
                .standaloneSetup(new GeocodingController(search), new RoutingController(engine, new MatrixService(engine, 2), 4))
                .setControllerAdvice(new ApiExceptionHandler(notifier))
                .defaultRequest(get("/").accept(MediaType.APPLICATION_JSON))
                .build();
    }

    @Test
    void nonNumericParameterIsABadRequestNotAServerError() throws Exception {
        mvc.perform(get("/v1/geocoding/search").param("q", "rennes").param("limit", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Valeur invalide pour le parametre 'limit' : 'abc'."));
        verify(notifier, never()).notifyError(any(), any(), any());
    }

    @Test
    void unknownResultTypeIsABadRequest() throws Exception {
        mvc.perform(get("/v1/geocoding/search").param("q", "rennes").param("types", "poi,chateau"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void typesParameterIsParsed() throws Exception {
        when(search.search(any(), anyInt(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(get("/v1/geocoding/search").param("q", "rennes").param("types", "poi,street"))
                .andExpect(status().isOk());
        verify(search).search("rennes", 10, null, null, Set.of(
                bzh.stackbzh.org.geocoding.GeoKind.POI, bzh.stackbzh.org.geocoding.GeoKind.STREET));
    }

    @Test
    void pointWithoutRoadIsUnprocessableAndNotReported() throws Exception {
        when(engine.routeThrough(any())).thenThrow(new RoutingEngine.NoRouteException("Aucun itineraire possible : point en mer"));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("Aucun itineraire possible : point en mer"));
        verify(notifier, never()).notifyError(any(), any(), any());
    }

    @Test
    void engineDownIsUnavailableAndReported() throws Exception {
        when(engine.routeThrough(any())).thenThrow(new RoutingEngine.RoutingException("Moteur indisponible"));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE))
                .andExpect(status().isServiceUnavailable());
        verify(notifier).notifyError(any(), any(), any());
    }

    @Test
    void unexpectedErrorHidesInternalsFromTheClient() throws Exception {
        when(engine.routeThrough(any())).thenThrow(new IllegalStateException("secret interne"));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Erreur interne du serveur : voir les logs."));
        verify(notifier).notifyError(any(), any(), any());
    }

    @Test
    void unreadableJsonDoesNotExposeJavaTypes() throws Exception {
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":{\"lat\":\"x\",\"lon\":0}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("java.lang"))));
    }

    @Test
    void invalidFieldIsNamedInTheResponse() throws Exception {
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":{\"lat\":999,\"lon\":0},\"to\":{\"lat\":47,\"lon\":-1}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("from.lat")));
    }

    @Test
    void tooManyMatrixPointsIsABadRequest() throws Exception {
        String three = "{\"points\":[{\"lat\":48,\"lon\":-1},{\"lat\":48,\"lon\":-2},{\"lat\":48,\"lon\":-3}]}";
        mvc.perform(post("/v1/routing/matrix").contentType(MediaType.APPLICATION_JSON).content(three))
                .andExpect(status().isBadRequest());
    }

    @Test
    void overlongQueryIsABadRequest() throws Exception {
        mvc.perform(get("/v1/geocoding/search").param("q", "a".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("trop long")));
        verify(notifier, never()).notifyError(any(), any(), any());
    }

    @Test
    void nonFinitePositionIsABadRequest() throws Exception {
        mvc.perform(get("/v1/geocoding/search").param("q", "rennes").param("lat", "NaN").param("lon", "-1.6"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void internalIllegalArgumentIsAServerErrorNotAClientError() throws Exception {
        // Une IAE levee par une bibliotheque ou un bug n'est pas la faute du client : 500 notifie, message masque.
        when(engine.routeThrough(any())).thenThrow(new IllegalArgumentException("detail interne GraphHopper"));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Erreur interne du serveur : voir les logs."));
        verify(notifier).notifyError(any(), any(), any());
    }

    @Test
    void busyServerAnswers429WithRetryAfterAndIsNotReported() throws Exception {
        when(engine.routeThrough(any())).thenThrow(new ConcurrencyLimiter.TooManyRequestsException("Serveur occupe"));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Retry-After", String.valueOf(ConcurrencyLimiter.RETRY_AFTER_SECONDS)))
                .andExpect(jsonPath("$.detail").value("Serveur occupe"));
        verify(notifier, never()).notifyError(any(), any(), any());
    }

    @Test
    void clientDisconnectIsNotReported() throws Exception {
        when(engine.routeThrough(any())).thenThrow(new IllegalStateException("ecriture impossible",
                new java.io.IOException("Broken pipe")));
        mvc.perform(post("/v1/routing/route").contentType(MediaType.APPLICATION_JSON).content(ROUTE));
        verify(notifier, never()).notifyError(any(), any(), any());
    }
}
