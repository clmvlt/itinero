package bzh.stackbzh.org.notification;

import bzh.stackbzh.org.optimization.OptimizationNotice;
import bzh.stackbzh.org.optimization.dto.SkippedVisitDto;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Met en forme les {@link OptimizationNotice} pour Discord : l'optimisation publie un evenement, sans connaitre le
 * canal de notification. {@link DiscordNotifier} est asynchrone : la requete HTTP n'attend jamais l'envoi.
 */
@Component
public class OptimizationNoticeListener {

    private final DiscordNotifier notifier;

    public OptimizationNoticeListener(DiscordNotifier notifier) {
        this.notifier = notifier;
    }

    @EventListener
    public void onDepotRejected(OptimizationNotice.DepotRejected notice) {
        notifier.notifyError("Optimisation refusee : depot non rattachable (400)",
                notice.message() + "\nDepot : (" + notice.lat() + ", " + notice.lon() + ")");
    }

    @EventListener
    public void onVisitsSkipped(OptimizationNotice.VisitsSkipped notice) {
        notifier.notifyError("Optimisation : " + notice.skipped().size() + " visite(s) ecartee(s)",
                details(notice));
    }

    static String details(OptimizationNotice.VisitsSkipped notice) {
        StringBuilder sb = new StringBuilder("Points non rattachables au reseau routier, exclus de la tournee :\n");
        for (SkippedVisitDto s : notice.skipped()) {
            sb.append("- ").append(s.name() != null ? s.name() : s.id())
                    .append(" (").append(s.lat()).append(", ").append(s.lon()).append(") : ")
                    .append(s.reason());
            if (s.snapDistanceMeters() != null) {
                sb.append(" — route la plus proche a ").append(Math.round(s.snapDistanceMeters())).append(" m");
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
