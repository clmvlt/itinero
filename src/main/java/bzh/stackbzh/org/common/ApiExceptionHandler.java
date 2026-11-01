package bzh.stackbzh.org.common;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.routing.RoutingEngine;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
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
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final DiscordNotifier notifier;

    public ApiExceptionHandler(DiscordNotifier notifier) {
        this.notifier = notifier;
    }

    @ExceptionHandler({
            RoutingEngine.RoutingException.class,
            AddressSearchService.GeocodingUnavailableException.class,
            ServiceUnavailableException.class})
    public ProblemDetail handleUnavailable(RuntimeException ex) {
        notifier.notifyError("Service indisponible (503)", ex.getMessage());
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

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleBadRequest(IllegalArgumentException ex) {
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
        if (cause instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
            String field = mapping.getPath().stream()
                    .map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
                    .collect(Collectors.joining("."));
            return badRequest("Valeur invalide pour le champ '" + field + "'.");
        }
        return badRequest(cause instanceof JsonParseException parse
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
        log.error("Erreur interne non geree", ex);
        notifier.notifyError("Erreur interne (500)", ex.toString());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne du serveur : voir les logs.");
        pd.setTitle("Erreur interne");
        return pd;
    }

    public static class ServiceUnavailableException extends RuntimeException {
        public ServiceUnavailableException(String message) {
            super(message);
        }
    }
}
