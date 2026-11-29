package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.geocoding.dto.AddressResult;
import com.github.benmanes.caffeine.cache.Cache;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.search.IndexSearcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

/**
 * Index en service, avec bascule sans coupure. Chaque recherche prend une reference ({@link #acquire()} /
 * {@link #release}) sur la vue courante : une bascule ou un arret ne ferme les lecteurs qu'une fois la derniere
 * recherche terminee (avant, l'ancien code fermait le lecteur sous les recherches en cours).
 */
final class GeoIndexHolder {

    private static final Logger log = LoggerFactory.getLogger(GeoIndexHolder.class);

    /**
     * Lecteurs ouverts a un instant donne, et le cache des reponses calculees SUR CES lecteurs. Une bascule en publie
     * un nouveau, avec un cache vide : aucune reponse d'un ancien index ne peut survivre a une mise a jour.
     *
     * @param cache null si le cache est desactive
     */
    record View(MultiReader reader, IndexSearcher searcher, long addressCount, long poiCount, boolean hasPois,
                Cache<GeoSearchEngine.SearchKey, List<AddressResult>> cache) {
    }

    private volatile View view;

    /** Vue courante SANS reference : pour lire des compteurs, jamais pour chercher. */
    View current() {
        return view;
    }

    /** Prend une reference sur la vue courante (null si aucune) ; a rendre par {@link #release}. */
    View acquire() {
        while (true) {
            View current = view;
            if (current == null || current.reader().tryIncRef()) {
                return current;
            }
        }
    }

    static void release(View current) {
        try {
            current.reader().decRef();
        } catch (IOException e) {
            log.warn("Fermeture de l'ancien index impossible", e);
        }
    }

    /** Met {@code next} en service ; l'ancienne vue se ferme apres ses recherches en cours. */
    void publish(View next) throws IOException {
        View previous = view;
        view = next;
        if (previous != null) {
            previous.reader().decRef();
        }
    }

    /** Retire la vue (arret) : plus aucune recherche ne demarre, celles en cours finissent. */
    void retire() throws IOException {
        View current = view;
        view = null;
        if (current != null) {
            current.reader().decRef();
        }
    }
}
