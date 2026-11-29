package bzh.stackbzh.org.common;

/**
 * Rendu lisible d'une erreur pour les logs, {@code /status} et Discord.
 *
 * <p>Les erreurs reseau, disque ou de bibliotheque arrivent emballees : le message de surface (« Echec du
 * telechargement de ... ») ne dit rien de la cause. {@link #describe(Throwable)} deroule donc la chaine des causes.
 * Ne jamais remettre un simple {@code e.getMessage()} dans un message destine a l'exploitant.</p>
 */
public final class Errors {

    private static final int MAX_DEPTH = 4;
    private static final int MAX_LENGTH = 400;

    private Errors() {
    }

    /**
     * Ex : {@code IOException: closed <- IOException: fixed content-length: 5084334264, bytes received: 743 <- EOFException}.
     * Les messages repetes d'un niveau a l'autre ne sont ecrits qu'une fois ; resultat borne a 400 caracteres.
     */
    public static String describe(Throwable error) {
        if (error == null) {
            return "cause inconnue";
        }
        StringBuilder sb = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            String message = current.getMessage();
            boolean alreadySaid = message != null && !message.isBlank() && sb.indexOf(message) >= 0;
            if (!alreadySaid) {
                if (sb.length() > 0) {
                    sb.append(" <- ");
                }
                sb.append(message == null || message.isBlank()
                        ? current.getClass().getSimpleName()
                        : current.getClass().getSimpleName() + ": " + message);
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        String text = sb.toString().replace('\n', ' ');
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH - 3) + "..." : text;
    }
}
