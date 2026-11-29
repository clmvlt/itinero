package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.ApiExceptionHandler;
import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.optimization.dto.DispatchResponse;
import bzh.stackbzh.org.optimization.dto.OptimizeResponse;
import bzh.stackbzh.org.routing.RoutingEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.ZoneId;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contrat HTTP de /v1/optimization : validation (400), erreurs metier, forme de la reponse. */
class OptimizationControllerTest {

    private static final String DEPOT = "\"depot\":{\"lat\":48.1,\"lon\":-1.6}";
    private static final String VISIT = "{\"id\":\"A\",\"lat\":48.2,\"lon\":-1.7}";

    private final OptimizationService service = mock(OptimizationService.class);
    private final DiscordNotifier notifier = mock(DiscordNotifier.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        OptimizationProperties properties = new OptimizationProperties(3600, ZoneId.of("Europe/Paris"), 4,
                new OptimizationProperties.Budget(10, 60), new OptimizationProperties.ShipmentsBudget(5, 60));
        mvc = MockMvcBuilders.standaloneSetup(new OptimizationController(service, properties))
                .setControllerAdvice(new ApiExceptionHandler(notifier))
                .build();
    }

    @Test
    void optimizeReturnsTheServiceAnswer() throws Exception {
        when(service.optimize(any())).thenReturn(new OptimizeResponse("0hard/-10soft", true, 0, 0, 0, 3600, null,
                12, 10, 1000.0, List.of(), List.of()));

        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.feasible").value(true))
                .andExpect(jsonPath("$.solvingDurationMillis").value(12))
                .andExpect(jsonPath("$.routes").isArray());
    }

    @Test
    void aRequestWithoutAnyPointIsRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void missingDepotOrInvalidCoordinatesAreBadRequests() throws Exception {
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[{\"lat\":148.2,\"lon\":-1.7}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[{\"lat\":48.2,\"lon\":-1.7,\"demand\":-1}]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void dispatchRequiresAVehicleCount() throws Exception {
        mvc.perform(post("/v1/optimization/dispatch").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void dispatchReturnsTheServiceAnswer() throws Exception {
        when(service.dispatch(any())).thenReturn(new DispatchResponse("0hard/-10soft", true, 0, 0, 0, 3600, 10, 9876,
                2, 1, 10, 1000.0, 10, new DispatchResponse.BalanceDto(10, 10, 10, 0), List.of(), List.of()));

        mvc.perform(post("/v1/optimization/dispatch").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"vehicleCount\":2,\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.solvingBudgetSeconds").value(10))
                .andExpect(jsonPath("$.balance.spreadSeconds").value(0));
    }

    @Test
    void businessErrorsKeepTheirStatusAndAreNotReportedAsServerErrors() throws Exception {
        when(service.optimize(any())).thenThrow(new InvalidRequestException("Depot non routable"));
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Depot non routable"));

        doThrow(new RoutingEngine.NoRouteException("Aucune route")).when(service).optimize(any());
        mvc.perform(post("/v1/optimization/optimize").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + DEPOT + ",\"visits\":[" + VISIT + "]}"))
                .andExpect(status().isUnprocessableEntity());
        verify(notifier, never()).notifyError(any(), any(), any());
    }
}
