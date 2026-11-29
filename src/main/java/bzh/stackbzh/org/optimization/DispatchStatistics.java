package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.dto.DispatchResponse;
import bzh.stackbzh.org.optimization.dto.RouteDto;

import java.util.List;

/**
 * Indicateurs d'equilibre d'un {@code /dispatch}, calcules sur les tournees UTILISEES (une tournee vide ne compte
 * pas dans l'ecart) ; {@code totalDurationSeconds} les somme toutes.
 */
record DispatchStatistics(int usedVehicleCount, long totalDurationSeconds, DispatchResponse.BalanceDto balance) {

    static final DispatchStatistics EMPTY = new DispatchStatistics(0, 0, new DispatchResponse.BalanceDto(0, 0, 0, 0));

    static DispatchStatistics of(List<RouteDto> routes) {
        long longest = 0;
        long shortest = Long.MAX_VALUE;
        long sumUsed = 0;
        long totalDuration = 0;
        int used = 0;
        for (RouteDto route : routes) {
            totalDuration += route.durationSeconds();
            if (route.stops().isEmpty()) {
                continue;
            }
            used++;
            sumUsed += route.durationSeconds();
            longest = Math.max(longest, route.durationSeconds());
            shortest = Math.min(shortest, route.durationSeconds());
        }
        DispatchResponse.BalanceDto balance = used == 0
                ? new DispatchResponse.BalanceDto(0, 0, 0, 0)
                : new DispatchResponse.BalanceDto(longest, shortest, Math.round((double) sumUsed / used),
                        longest - shortest);
        return new DispatchStatistics(used, totalDuration, balance);
    }
}
