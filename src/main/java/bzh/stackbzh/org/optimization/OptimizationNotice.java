package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.dto.SkippedVisitDto;

import java.util.List;

/**
 * Evenements publies par l'optimisation pour l'exploitation (notification Discord). Le metier ne connait pas le
 * canal : il publie un {@code ApplicationEvent} et {@code notification.OptimizationNoticeListener} le met en forme.
 */
public sealed interface OptimizationNotice {

    /** Le depot n'est pas rattachable au reseau routier : la requete est refusee (400). */
    record DepotRejected(String message, double lat, double lon) implements OptimizationNotice {
    }

    /** Des visites ont ete ecartees (non rattachables, ou l'autre extremite de leur mission l'etait). */
    record VisitsSkipped(List<SkippedVisitDto> skipped) implements OptimizationNotice {
        public VisitsSkipped {
            skipped = List.copyOf(skipped);
        }
    }
}
