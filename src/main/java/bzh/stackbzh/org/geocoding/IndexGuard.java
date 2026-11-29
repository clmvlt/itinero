package bzh.stackbzh.org.geocoding;

import java.io.IOException;
import java.util.Locale;

/**
 * Garde-fou avant de publier un index reconstruit. L'index est ecrit dans le dossier de l'index en service mais n'est
 * publie qu'au commit ({@code commitOnClose=false}) : lever une exception avant le commit conserve donc l'index
 * precedent.
 *
 * <p>Pourquoi : un CSV BAN dont une colonne a ete renommee, ou un extrait OSM tronque, donnaient un index VIDE (toutes
 * les lignes ignorees) qui remplacait silencieusement le bon, puis le composant s'affichait pret avec « -1 adresses »
 * et la recherche repondait 503 jusqu'a la mise a jour suivante.</p>
 */
final class IndexGuard {

    /** Baisse maximale toleree par rapport a l'index remplace (20 %) : au-dela, c'est un fichier source anormal. */
    static final double MAX_DROP = 0.20;

    private IndexGuard() {
    }

    /**
     * @param what     ce qui est indexe, pour le message ("adresses", "points d'interet")
     * @param built    nombre d'entrees du nouvel index
     * @param previous nombre d'entrees de l'index en service (0 = aucun)
     * @throws IOException si le nouvel index est vide ou s'il a perdu plus de {@link #MAX_DROP} des entrees
     */
    static void checkBeforeCommit(String what, long built, long previous) throws IOException {
        if (built <= 0) {
            throw new IOException("Aucune entree (" + what + ") indexee : fichier source vide ou format inattendu. "
                    + "L'index precedent est conserve.");
        }
        if (previous > 0 && built < previous * (1 - MAX_DROP)) {
            throw new IOException(String.format(Locale.ROOT,
                    "Nouvel index anormalement petit : %d %s contre %d dans l'index en service (-%.0f %%, maximum "
                            + "tolere -%.0f %%). L'index precedent est conserve.",
                    built, what, previous, 100.0 * (previous - built) / previous, 100 * MAX_DROP));
        }
    }
}
