package bzh.stackbzh.org.common;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.routing.RoutingEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DatabindException;

import java.io.IOException;
import java.util.stream.Collectors;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final DiscordNotifier notifier;

    public ApiExceptionHandler(DiscordNotifier notifier) {
        this.notifier = notifier;
    }

    /** Limite de traitements simultanes atteinte : le client doit reessayer plus tard. Pas une panne : pas de notification. */
    @ExceptionHandler(ConcurrencyLimiter.TooManyRequestsException.class)
    public org.springframework.http.ResponseEntity<ProblemDetail> handleTooManyRequests(
            ConcurrencyLimiter.TooManyRequestsException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
        pd.setTitle("Trop de requetes simultanees");
        return org.springframework.http.ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(org.springframework.http.HttpHeaders.RETRY_AFTER,
                        String.valueOf(ConcurrencyLimiter.RETRY_AFTER_SECONDS))
                .body(pd);
    }

    @ExceptionHandler({
            RoutingEngine.RoutingException.class,
            AddressSearchService.GeocodingUnavailableException.class,
            ServiceUnavailableException.class})
    public ProblemDetail handleUnavailable(RuntimeException ex) {
        // Cle anti-spam = nature de la panne : un moteur arrete fait echouer chaque requete, une alerte suffit.
        notifier.notifyError("Service indisponible (503)", ex.getMessage(), "503|" + ex.getClass().getName());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        pd.setTitle("Service indisponible");
        return pd;
    }

    /** Requete bien formee mais sans solution (point en mer...) : le service va bien, pas de notification. */
    @ExceptionHandler(RoutingEngine.NoRouteException.class)
    public ProblemDetail handleNoRoute(RoutingEngine.NoRouteException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
        pd.setTitle("Aucun itineraire");
        return pd;
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ProblemDetail handleBadRequest(InvalidRequestException ex) {
        return badRequest(ex.getMessage());
    }

    /** Le detail par defaut de Spring ("Invalid request content.") ne dit pas quel champ corriger. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleInvalidBody(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getAllErrors().stream()
                .map(e -> e instanceof FieldError field
                        ? field.getField() + " : " + field.getDefaultMessage() : e.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining(" ; "));
        return badRequest(detail);
    }

    /** Designe le champ fautif : le message de Jackson expose des noms de classes Java. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(ex);
        if (cause instanceof DatabindException mapping && !mapping.getPath().isEmpty()) {
            String field = mapping.getPath().stream()
                    .map(r -> r.getPropertyName() != null ? r.getPropertyName() : "[" + r.getIndex() + "]")
                    .collect(Collectors.joining("."));
            return badRequest("Valeur invalide pour le champ '" + field + "'.");
        }
        return badRequest(cause instanceof StreamReadException parse
                ? "JSON invalide : " + parse.getOriginalMessage() : "Corps de requete illisible ou absent.");
    }

    /** Ex : {@code limit=abc}. Ce n'est pas une {@link ErrorResponse} : sans ce cas, elle deviendrait un 500. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return badRequest("Valeur invalide pour le parametre '" + ex.getName() + "' : '" + ex.getValue() + "'.");
    }

    private static ProblemDetail badRequest(String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        pd.setTitle("Requete invalide");
        return pd;
    }

    /**
     * Filet de securite : toute exception non prevue devient un 500 ProblemDetail
     * ET est signalee sur Discord. Les erreurs web standard de Spring (404 ressource
     * inconnue, 400 de validation @Valid, 405...) implementent {@link ErrorResponse} :
     * on renvoie leur ProblemDetail d'origine sans notifier (erreurs client, pas de spam).
     * Le detail technique reste dans les logs et sur Discord, pas dans la reponse publique.
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        if (ex instanceof ErrorResponse er) {
            return er.getBody();
        }
        if (isClientDisconnect(ex)) {
            // Le client a ferme la connexion (onglet ferme, timeout cote client sur une /dispatch de 60 s...) :
            // rien a lui repondre, et ce n'est pas une panne. Avant : log ERROR + notification Discord a chaque fois.
            log.debug("Client deconnecte avant la fin de la reponse : {}", ex.toString());
            return null;
        }
        log.error("Erreur interne non geree", ex);
        // Cle anti-spam = type d'exception + lieu : le message varie d'une requete a l'autre (identifiants, valeurs),
        // une cle sur le texte complet laissait passer chaque occurrence du meme bug.
        String origin = origin(ex);
        notifier.notifyError("Erreur interne (500)", Errors.describe(ex) + (origin.isEmpty() ? "" : "\nOrigine : " + origin),
                "500|" + ex.getClass().getName() + "|" + origin);
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne du serveur : voir les logs.");
        pd.setTitle("Erreur interne");
        return pd;
    }

    /** Premiere ligne de la pile : {@code Classe.methode:ligne}, ou vide si inconnue. */
    static String origin(Throwable ex) {
        StackTraceElement[] stack = ex.getStackTrace();
        if (stack.length == 0) {
            return "";
        }
        StackTraceElement top = stack[0];
        return top.getClassName() + "." + top.getMethodName() + ":" + top.getLineNumber();
    }

    /** Deconnexion du client pendant l'ecriture de la reponse (Tomcat ClientAbortException, Spring async...). */
    static boolean isClientDisconnect(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof AsyncRequestNotUsableException
                    || "ClientAbortException".equals(t.getClass().getSimpleName())) {
                return true;
            }
            String message = t.getMessage();
            if (t instanceof IOException && message != null
                    && (message.contains("Broken pipe") || message.contains("Connection reset by peer")
                    || message.contains("connexion etablie a ete abandonnee"))) {
                return true;
            }
        }
        return false;
    }

    public static class ServiceUnavailableException extends RuntimeException {
        public ServiceUnavailableException(String message) {
            super(message);
        }
    }
}
