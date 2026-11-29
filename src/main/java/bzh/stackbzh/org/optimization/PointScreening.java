package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.optimization.dto.SkipReason;
import bzh.stackbzh.org.optimization.dto.SkippedVisitDto;
import bzh.stackbzh.org.optimization.dto.VisitDto;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.routing.dto.Coordinate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifie chaque point contre le reseau routier avant toute optimisation, et construit les {@link Visit} du
 * solveur pour ceux qui sont retenus :
 * <ul>
 *   <li>depot non rattachable : 400 ({@link InvalidRequestException}) ;</li>
 *   <li>visite non rattachable ou trop loin d'une route : ecartee, motif dans {@code skippedVisits} ;</li>
 *   <li>mission dont UNE extremite est ecartee : ecartee EN ENTIER ({@code PAIRED_POINT_SKIPPED}), sinon la
 *   contrainte dure d'appairage serait insatisfiable et toute la tournee infaisable.</li>
 * </ul>
 * Les deux cas signales a l'exploitation sont publies en {@link OptimizationNotice}.
 */
@Component
public class PointScreening {

    private final RoutingEngine routingEngine;
    private final TimeAxis timeAxis;
    private final ApplicationEventPublisher events;

    public PointScreening(RoutingEngine routingEngine, TimeAxis timeAxis, ApplicationEventPublisher events) {
        this.routingEngine = routingEngine;
        this.timeAxis = timeAxis;
        this.events = events;
    }

    /**
     * @param maxWaiting limite d'attente effective (s), {@code null} = aucune
     */
    PreparedProblem screen(Coordinate depotCoord, List<VisitSpec> specs, LocalDateTime requestedDeparture,
                           Integer maxWaiting) {
        RoutingEngine.PointCheck depotCheck = routingEngine.checkPoint(depotCoord.lat(), depotCoord.lon());
        if (depotCheck.status() != RoutingEngine.PointStatus.OK) {
            String message = depotMessage(depotCheck);
            events.publishEvent(new OptimizationNotice.DepotRejected(message, depotCoord.lat(), depotCoord.lon()));
            throw new InvalidRequestException(message);
        }

        // Origine des temps de la tournee : toutes les fenetres horaires deviennent des offsets (s) depuis cet instant.
        LocalDateTime departureTime = timeAxis.departureTime(requestedDeparture);
        Long maxWaitingLong = maxWaiting == null ? null : maxWaiting.longValue();
        Location depot = new Location("depot", depotCoord.lat(), depotCoord.lon());

        // Passe 1 : rattachement de chaque point au reseau routier.
        Map<String, VisitSpec> routable = new LinkedHashMap<>();
        Map<String, SkippedVisitDto> skippedById = new LinkedHashMap<>();
        for (VisitSpec spec : specs) {
            RoutingEngine.PointCheck check = routingEngine.checkPoint(spec.dto().lat(), spec.dto().lon());
            if (check.status() == RoutingEngine.PointStatus.OK) {
                routable.put(spec.id(), spec);
            } else {
                skippedById.put(spec.id(), toSkipped(spec, check));
            }
        }

        // Passe 2 : une mission est ecartee EN ENTIER ou pas du tout.
        for (VisitSpec spec : specs) {
            if (spec.pairedId() != null && skippedById.containsKey(spec.pairedId())
                    && routable.remove(spec.id()) != null) {
                skippedById.put(spec.id(), newSkipped(spec, SkipReason.PAIRED_POINT_SKIPPED, null));
            }
        }

        // Passe 3 : construction des visites retenues, puis cablage croise des paires.
        List<Visit> visits = new ArrayList<>();
        Map<String, VisitDto> dtoById = new HashMap<>();
        Map<String, Visit> visitById = new HashMap<>();
        for (VisitSpec spec : routable.values()) {
            VisitDto dto = spec.dto();
            Location loc = new Location("loc-" + spec.id(), dto.lat(), dto.lon());
            Visit visit = new Visit(spec.id(), dto.name(), loc, dto.resolvedDemand(),
                    dto.resolvedServiceDurationSeconds(),
                    timeAxis.offsetSeconds(departureTime, dto.timeWindowStart()),
                    timeAxis.offsetSeconds(departureTime, dto.timeWindowEnd()),
                    maxWaitingLong);
            visit.setShipment(spec.shipmentId(), spec.stopType());
            dtoById.put(spec.id(), dto);
            visitById.put(spec.id(), visit);
            visits.add(visit);
        }
        for (VisitSpec spec : routable.values()) {
            if (spec.pairedId() != null) {
                visitById.get(spec.id()).setPairedVisit(visitById.get(spec.pairedId()));
            }
        }

        List<SkippedVisitDto> skipped = new ArrayList<>(skippedById.values());
        if (!skipped.isEmpty()) {
            events.publishEvent(new OptimizationNotice.VisitsSkipped(skipped));
        }
        return new PreparedProblem(depot, visits, dtoById, skipped, departureTime, maxWaiting);
    }

    private static String depotMessage(RoutingEngine.PointCheck check) {
        if (check.status() == RoutingEngine.PointStatus.TOO_FAR) {
            return "Depot trop eloigne du reseau routier ("
                    + Math.round(check.snapDistanceMeters())
                    + " m de la route la plus proche). Optimisation impossible.";
        }
        return "Depot non routable : aucune route a proximite (coordonnees en mer, "
                + "hors de la zone couverte, ou reseau deconnecte). Optimisation impossible.";
    }

    private static SkippedVisitDto toSkipped(VisitSpec spec, RoutingEngine.PointCheck check) {
        SkipReason reason = check.status() == RoutingEngine.PointStatus.TOO_FAR
                ? SkipReason.TOO_FAR : SkipReason.UNROUTABLE;
        Double distance = Double.isNaN(check.snapDistanceMeters()) ? null : check.snapDistanceMeters();
        return newSkipped(spec, reason, distance);
    }

    private static SkippedVisitDto newSkipped(VisitSpec spec, SkipReason reason, Double distance) {
        VisitDto dto = spec.dto();
        return new SkippedVisitDto(spec.id(), dto.name(), dto.lat(), dto.lon(), reason, distance,
                spec.shipmentId(), spec.stopType());
    }
}
