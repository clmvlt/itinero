package bzh.stackbzh.org.common;

/**
 * Requete refusee pour une raison metier (parametre incoherent, identifiant duplique, depot non rattachable...) :
 * renvoyee en 400 avec ce message comme detail, sans notification.
 *
 * <p>Distincte de {@link IllegalArgumentException} : celle-ci peut venir d'une bibliotheque (GraphHopper, Lucene)
 * ou d'un bug. Avant, toute IAE devenait un 400 qui exposait un message interne et masquait l'erreur serveur.</p>
 */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
