package bzh.stackbzh.org.data;

import java.io.InputStream;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Etat d'un telechargement, partage entre ses tentatives successives (permet la reprise) : octets recus,
 * taille annoncee et validateur de version pour {@code If-Range}. Extrait de {@link DataDownloadService}.
 */
final class Transfer {
    final String url;
    final Path tmp;
    final Path directory;
    final String name;
    /** Octets deja ecrits dans {@code .part}. */
    long received;
    /** Taille totale attendue, -1 si le serveur ne l'annonce pas. */
    long total = -1;
    /** Validateur pour {@code If-Range} : ETag fort, sinon date de publication. */
    String validator;
    Instant lastModified;
    volatile boolean stalled;

    Transfer(String url, Path tmp, Path directory, String name) {
        this.url = url;
        this.tmp = tmp;
        this.directory = directory;
        this.name = name;
    }

    /** Retient de quoi reprendre le transfert : taille totale et validateur de version. */
    void capture(HttpResponse<InputStream> response, boolean partial) {
        HttpHeaders headers = response.headers();
        headers.firstValue("Last-Modified").map(DataFiles::parseHttpDate)
                .ifPresent(instant -> lastModified = instant);
        if (validator == null) {
            // Un ETag faible (W/"...") n'a pas le droit de servir a If-Range : repli sur la date.
            String etag = headers.firstValue("ETag").filter(v -> !v.startsWith("W/")).orElse(null);
            validator = etag != null ? etag : headers.firstValue("Last-Modified").orElse(null);
        }
        long announced = partial
                ? totalFromContentRange(headers.firstValue("Content-Range").orElse(null))
                : headers.firstValueAsLong("Content-Length").orElse(-1);
        if (announced > 0) {
            total = announced;
        } else if (!partial) {
            total = -1;
        }
    }

    /** {@code bytes 1024-5119/5120} donne 5120 ; taille inconnue ou en-tete absent donne -1. */
    private static long totalFromContentRange(String header) {
        if (header == null) {
            return -1;
        }
        int slash = header.lastIndexOf('/');
        if (slash < 0) {
            return -1;
        }
        try {
            return Long.parseLong(header.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** " (12,3 Mo recus sur 5,1 Go)" pour un message d'echec, vide si rien n'a ete recu. */
    String describeReceived() {
        if (received <= 0) {
            return "";
        }
        return " (" + DataUpdateReport.formatBytes(received)
                + (total > 0 ? " recus sur " + DataUpdateReport.formatBytes(total) : " recus") + ")";
    }
}
