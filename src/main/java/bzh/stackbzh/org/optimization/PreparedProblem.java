package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.optimization.dto.SkippedVisitDto;
import bzh.stackbzh.org.optimization.dto.VisitDto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Sortie de {@link PointScreening} : depot verifie, visites rattachables au reseau (missions cablees), visites
 * ecartees, origine des temps et limite d'attente effective ({@code null} = aucune).
 */
record PreparedProblem(Location depot, List<Visit> visits, Map<String, VisitDto> dtoById,
                       List<SkippedVisitDto> skipped, LocalDateTime departureTime, Integer maxWaiting) {
}
