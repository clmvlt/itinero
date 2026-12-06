package bzh.stackbzh.org.data;

import bzh.stackbzh.org.common.Errors;
import bzh.stackbzh.org.data.DataDownloadService.DataDownloadException;
import bzh.stackbzh.org.data.DataDownloadService.DownloadResult;
import bzh.stackbzh.org.status.StatusRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Robustesse du telechargement, sans Spring ni reseau externe : un serveur HTTP minimal (socket brut,
 * pour pouvoir <b>couper la connexion en plein corps de reponse</b> comme le fait un CDN qui lache)
 * rejoue les pannes constatees en production sur l'extrait OSM de 5 Go.
 *
 * <p>Ce que ces tests verrouillent :
 * <ul>
 *   <li>une coupure ne fait pas perdre les octets deja recus (reprise en {@code Range}) ;</li>
 *   <li>une erreur definitive (404) n'est pas reessayee cinq fois pour rien ;</li>
 *   <li>si la version publiee change en cours de route, le fichier repart de zero : jamais deux
 *       versions concatenees (un .pbf ainsi corrompu casserait la construction du graphe) ;</li>
 *   <li>le message d'erreur porte la cause reelle et les octets recus — c'est ce qui manquait au
 *       compte rendu Discord, qui disait seulement « Echec du telechargement de &lt;url&gt; ».</li>
 * </ul>
 */
class DataDownloadRetryTest {

    private static final int SIZE = 300_000;
    private static final byte[] V1 = payload(SIZE, 1);
    private static final byte[] V2 = payload(SIZE, 2);
    private static final String LAST_MODIFIED = DateTimeFormatter.RFC_1123_DATE_TIME
            .format(ZonedDateTime.of(2026, 9, 18, 4, 31, 0, 0, ZoneOffset.UTC));
    private static final Instant PUBLISHED = Instant.parse("2026-09-18T04:31:00Z");

    @TempDir
    Path dir;

    private FakeServer server;

    @AfterEach
    void stopServer() throws IOException {
        if (server != null) {
            server.close();
        }
    }

    /** Contenu deterministe : une concatenation de deux versions se verrait immediatement. */
    private static byte[] payload(int size, int version) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) ((i * 31 + version * 7) & 0xFF);
        }
        return bytes;
    }

    /** Service configure pour des tests rapides : 3 tentatives, 1 s d'attente entre deux. */
    private DataDownloadService service() {
        return new DataDownloadService(new StatusRegistry(),
                new DataProperties(true, "0 0 8 * * SUN", true, new DataProperties.Download(3, 1, 10)));
    }

    @Test
    void uneCoupureEnPleinTransfertEstRepriseLaOuElleSestArretee() throws IOException {
        // 1re tentative : la connexion tombe a 40 % du fichier (cas Geofabrik constate en production).
        server = new FakeServer((request, out, attempt) ->
                sendFile(request, out, V1, "\"v1\"", attempt == 1 ? SIZE * 2 / 5 : -1));

        Path target = dir.resolve("file.bin");
        DownloadResult result = service().download(server.url(), target);

        assertEquals(SIZE, result.bytes());
        assertArrayEquals(V1, Files.readAllBytes(target), "le fichier reconstitue doit etre identique a la source");
        assertEquals(2, server.requests(), "la 2e requete doit reprendre le transfert, pas le recommencer");
        assertEquals("bytes=" + (SIZE * 2 / 5) + "-", server.lastRange(), "la reprise doit repartir de l'octet recu");
        assertEquals("\"v1\"", server.lastIfRange(), "la reprise doit etre protegee par If-Range");
        assertFalse(Files.exists(dir.resolve("file.bin.part")), "le fichier temporaire doit etre resorbe");
        // La convention de version (mtime = date de publication) reste respectee apres une reprise.
        assertEquals(PUBLISHED, result.remoteLastModified());
        assertEquals(PUBLISHED, DataFiles.localVersion(target));
    }

    @Test
    void desCoupuresRepeteesQuiFontAvancerLeTransfertNEpuisentPasLesTentatives() throws IOException {
        // Transfert bride sur des heures : la connexion tombe plus souvent que le nombre de tentatives configure (3).
        int size = 6 * 1024 * 1024;
        int perConnection = 3 * 512 * 1024;
        byte[] big = payload(size, 1);
        server = new FakeServer((request, out, attempt) -> sendFile(request, out, big, "\"v1\"", perConnection));

        Path target = dir.resolve("file.bin");
        DownloadResult result = service().download(server.url(), target);

        assertEquals(size, result.bytes());
        assertArrayEquals(big, Files.readAllBytes(target));
        assertEquals(4, server.requests(), "chaque connexion apporte 1,5 Mo : 4 suffisent, sans echec definitif");
    }

    @Test
    void unePublicationPendantLeTransfertFaitRepartirDeZero() throws IOException {
        // Le serveur republie entre les deux tentatives : If-Range ne correspond plus -> 200 complet.
        server = new FakeServer((request, out, attempt) -> {
            if (attempt == 1) {
                sendFile(request, out, V1, "\"v1\"", SIZE / 2);
            } else {
                sendFile(request, out, V2, "\"v2\"", -1);
            }
        });

        Path target = dir.resolve("file.bin");
        DownloadResult result = service().download(server.url(), target);

        assertEquals(SIZE, result.bytes());
        assertArrayEquals(V2, Files.readAllBytes(target),
                "le fichier doit etre la nouvelle version entiere, jamais un melange des deux");
    }

    @Test
    void uneErreurDefinitiveEchoueImmediatementSansReessayer() throws IOException {
        server = new FakeServer((request, out, attempt) ->
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII)));

        DataDownloadException error = assertThrows(DataDownloadException.class,
                () -> service().download(server.url(), dir.resolve("file.bin")));

        assertEquals(1, server.requests(), "un 404 ne devient pas un 200 en reessayant");
        assertTrue(error.getMessage().contains("404"), error.getMessage());
        assertTrue(error.getMessage().contains("1 tentative"), error.getMessage());
    }

    @Test
    void unEchecPersistantDitCombienDOctetsOntEteRecus() throws IOException {
        server = new FakeServer((request, out, attempt) -> sendFile(request, out, V1, "\"v1\"", SIZE / 10));

        DataDownloadException error = assertThrows(DataDownloadException.class,
                () -> service().download(server.url(), dir.resolve("file.bin")));

        assertEquals(3, server.requests(), "les 3 tentatives configurees doivent etre utilisees");
        assertTrue(error.getMessage().contains("3 tentative"), error.getMessage());
        assertTrue(error.getMessage().contains("recus sur"), error.getMessage());
        assertFalse(Files.exists(dir.resolve("file.bin.part")), "l'espace disque doit etre rendu apres l'echec");
        assertFalse(Files.exists(dir.resolve("file.bin")), "aucun fichier tronque ne doit etre mis en place");
    }

    @Test
    void unServeurMuetEstCoupeParLeChienDeGardeEtLeTransfertReprend() throws IOException {
        // Le serveur envoie 40 % puis se tait en gardant la connexion ouverte : sans chien de garde, read() bloquerait
        // (ici 60 s ; en production indefiniment, et la mise a jour restait « en cours » pour toujours).
        server = new FakeServer((request, out, attempt) -> {
            if (attempt == 1) {
                sendFile(request, out, V1, "\"v1\"", SIZE * 2 / 5);
                sleepQuietly(60_000);
            } else {
                sendFile(request, out, V1, "\"v1\"", -1);
            }
        });
        DataDownloadService fast = new DataDownloadService(new StatusRegistry(), 3, Duration.ofMillis(100),
                Duration.ofMillis(500));

        long start = System.nanoTime();
        DownloadResult result = fast.download(server.url(), dir.resolve("file.bin"));

        assertArrayEquals(V1, Files.readAllBytes(result.target()));
        assertEquals("bytes=" + (SIZE * 2 / 5) + "-", server.lastRange(), "les octets recus avant le blocage sont gardes");
        assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(20)) < 0,
                "le blocage doit etre detecte en quelques fractions de seconde");
    }

    @Test
    void uneRepriseRefuseeEn416RepartDeZero() throws IOException {
        server = new FakeServer((request, out, attempt) -> {
            if (attempt == 1) {
                sendFile(request, out, V1, "\"v1\"", SIZE / 2);
            } else if (attempt == 2) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
            } else {
                sendFile(request, out, V1, "\"v1\"", -1);
            }
        });

        DownloadResult result = service().download(server.url(), dir.resolve("file.bin"));

        assertArrayEquals(V1, Files.readAllBytes(result.target()));
        assertEquals(3, server.requests());
        assertEquals(null, server.lastRange(), "apres un 416, le fichier est redemande en entier");
    }

    @Test
    void sansTamponLaDateDeVersionNEstPasPosee() throws IOException {
        // Mise a jour : la date de publication n'est posee qu'apres une reconstruction reussie (DataUpdateService).
        server = new FakeServer((request, out, attempt) -> sendFile(request, out, V1, "\"v1\"", -1));
        DownloadResult result = service().download(server.url(), dir.resolve("file.bin"), false);
        assertEquals(PUBLISHED, result.remoteLastModified());
        assertTrue(!PUBLISHED.equals(DataFiles.localVersion(result.target())));
    }

    /**
     * Schema de Geofabrik depuis decembre 2026 : l'ancien alias repond 301 vers le nouveau chemin, qui repond 307 vers
     * le fichier date. Avant, le client renvoyait « Statut HTTP inattendu 301 pour HEAD » (la cible etait en http://).
     */
    private static void geofabrikLike(Request request, OutputStream out, Responder file) throws IOException {
        String path = request.line().split(" ")[1];
        switch (path) {
            case "/europe/france-latest.osm.pbf" -> redirect(out, 301, "/europe/france/france-latest.osm.pbf");
            case "/europe/france/france-latest.osm.pbf" -> redirect(out, 307, "france-261205.osm.pbf");
            case "/europe/france/france-261205.osm.pbf" -> file.respond(request, out, 0);
            default -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
        }
    }

    private static void redirect(OutputStream out, int code, String location) throws IOException {
        String body = "<a href=\"" + location + "\">moved</a>";
        out.write(("HTTP/1.1 " + code + " Redirect\r\nLocation: " + location + "\r\nContent-Length: " + body.length()
                + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void laVerificationSuitLesRedirectionsJusquAuFichierDate() throws IOException {
        server = new FakeServer((request, out, attempt) -> geofabrikLike(request, out,
                (r, o, a) -> sendFile(r, o, V1, "\"v1\"", r.line().startsWith("HEAD") ? 0 : -1)));

        DataDownloadService.RemoteInfo info = service().head(server.url("/europe/france-latest.osm.pbf"));

        assertEquals("france-261205.osm.pbf", info.resolvedFileName());
        assertEquals(PUBLISHED, info.lastModified());
        assertEquals("\"v1\"", info.etag());
        assertEquals(SIZE, info.contentLength());
        assertEquals(3, server.requests(), "301 puis 307 puis le fichier, sans nouvelle tentative");
    }

    @Test
    void uneRepriseApresRedirectionGardeSesEnTetesRangeEtIfRange() throws IOException {
        AtomicInteger fileRequests = new AtomicInteger();
        server = new FakeServer((request, out, attempt) -> geofabrikLike(request, out,
                (r, o, a) -> sendFile(r, o, V1, "\"v1\"", fileRequests.incrementAndGet() == 1 ? SIZE / 2 : -1)));

        DownloadResult result = service().download(server.url("/europe/france/france-latest.osm.pbf"),
                dir.resolve("france-latest.osm.pbf"));

        assertArrayEquals(V1, Files.readAllBytes(result.target()));
        assertEquals(2, fileRequests.get(), "la coupure est reprise apres une nouvelle redirection");
        assertEquals("bytes=" + (SIZE / 2) + "-", server.lastRange(), "Range doit survivre a la redirection");
        assertEquals("\"v1\"", server.lastIfRange(), "If-Range doit survivre a la redirection");
    }

    @Test
    void uneBoucleDeRedirectionsEchoueSansReessayer() throws IOException {
        server = new FakeServer((request, out, attempt) -> redirect(out, 302, "/file.bin"));

        DataDownloadException error = assertThrows(DataDownloadException.class, () -> service().head(server.url()));

        assertTrue(error.isFatal());
        assertTrue(error.getMessage().contains("Trop de redirections"), error.getMessage());
        assertEquals(DataDownloadService.MAX_REDIRECTS + 1, server.requests(), "une seule serie de sauts, pas trois");
    }

    @Test
    void uneRedirectionHttpsVersHttpEstRemonteeEnHttps() {
        URI https = URI.create("https://download.geofabrik.de/europe/france-latest.osm.pbf");

        assertEquals(URI.create("https://download.geofabrik.de/europe/france/france-latest.osm.pbf"),
                DataDownloadService.redirectTarget(https,
                        "http://download.geofabrik.de/europe/france/france-latest.osm.pbf"));
        assertEquals(URI.create("https://mirror.example/a%20b.pbf?x=1"),
                DataDownloadService.redirectTarget(https, "http://mirror.example:80/a%20b.pbf?x=1"),
                "port 80 retire, encodage et parametres conserves");
        assertEquals(URI.create("https://download.geofabrik.de/europe/france-261205.osm.pbf"),
                DataDownloadService.redirectTarget(https, "france-261205.osm.pbf"), "Location relative");
        assertEquals(URI.create("http://127.0.0.1:8080/b"),
                DataDownloadService.redirectTarget(URI.create("http://127.0.0.1:8080/a"), "/b"),
                "une URL http d'origine reste en http");
        assertTrue(assertThrows(DataDownloadException.class,
                () -> DataDownloadService.redirectTarget(https, "http://bad host/")).isFatal());
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void leMessageDErreurRemonteLaChaineDesCauses() {
        // Le cas qui a motive la correction : une IOException nue enfouie sous une exception generique.
        Exception cause = new IOException("Connection reset");
        Exception wrapper = new IllegalStateException("lecture interrompue", cause);

        String described = Errors.describe(wrapper);

        assertTrue(described.contains("lecture interrompue"), described);
        assertTrue(described.contains("Connection reset"), described);
        assertEquals("cause inconnue", Errors.describe(null));
        // Une cause deja citee dans le message parent n'est pas repetee.
        assertEquals("DataDownloadException: echec : Connection reset",
                Errors.describe(new DataDownloadException("echec : Connection reset", cause)));
    }

    /**
     * Repond comme un serveur de fichiers : 206 + {@code Content-Range} si la requete porte un
     * {@code Range} dont le {@code If-Range} correspond encore, 200 complet sinon. En ecrivant moins
     * d'octets que le {@code Content-Length} annonce, on simule la coupure : le socket est ferme
     * juste apres par {@link FakeServer}.
     */
    private static void sendFile(Request request, OutputStream out, byte[] body, String etag, int bytesToWrite)
            throws IOException {
        String range = request.header("range");
        String ifRange = request.header("if-range");
        long from = 0;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=") && (ifRange == null || ifRange.equals(etag))) {
            from = Long.parseLong(range.substring("bytes=".length()).replace("-", ""));
            partial = true;
        }
        int remaining = (int) (body.length - from);
        StringBuilder head = new StringBuilder(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        head.append("Content-Length: ").append(remaining).append("\r\n");
        head.append("ETag: ").append(etag).append("\r\n");
        head.append("Last-Modified: ").append(LAST_MODIFIED).append("\r\n");
        head.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            head.append("Content-Range: bytes ").append(from).append('-').append(body.length - 1)
                    .append('/').append(body.length).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(body, (int) from, Math.min(bytesToWrite < 0 ? remaining : bytesToWrite, remaining));
        out.flush();
    }

    /** Requete HTTP recue (ligne de requete + en-tetes, en minuscules pour la recherche). */
    private record Request(String line, Map<String, String> headers) {
        String header(String name) {
            return headers.get(name);
        }
    }

    @FunctionalInterface
    private interface Responder {
        void respond(Request request, OutputStream out, int attempt) throws IOException;
    }

    /**
     * Serveur HTTP minimal sur la boucle locale. {@code com.sun.net.httpserver} ne convient pas ici :
     * il maintient la connexion ouverte apres une reponse tronquee, le client attend alors le chien
     * de garde au lieu de voir la coupure. Ici le socket est ferme des la reponse ecrite, ce qui
     * reproduit exactement une connexion lachee en plein transfert.
     */
    private static final class FakeServer implements AutoCloseable {

        private final ServerSocket socket;
        private final Thread thread;
        private final AtomicInteger requests = new AtomicInteger();
        private volatile String lastRange;
        private volatile String lastIfRange;
        private volatile boolean closed;

        private FakeServer(Responder responder) throws IOException {
            this.socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
            this.thread = new Thread(() -> serve(responder), "fake-file-server");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        /** Une connexion par thread : une reponse qui « se tait » (serveur muet) ne bloque pas les suivantes. */
        private void serve(Responder responder) {
            while (!closed) {
                Socket client;
                try {
                    client = socket.accept();
                } catch (IOException e) {
                    return;
                }
                Thread handler = new Thread(() -> handle(client, responder), "fake-file-server-conn");
                handler.setDaemon(true);
                handler.start();
            }
        }

        private void handle(Socket accepted, Responder responder) {
            try (Socket client = accepted) {
                client.setSoTimeout(5000);
                Request request = readRequest(client);
                if (request == null) {
                    return;
                }
                lastRange = request.header("range");
                lastIfRange = request.header("if-range");
                responder.respond(request, client.getOutputStream(), requests.incrementAndGet());
            } catch (IOException e) {
                // Coupure volontaire ou client parti : la tentative suivante ouvrira une connexion.
            }
        }

        private static Request readRequest(Socket client) throws IOException {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            String line = reader.readLine();
            if (line == null || line.isBlank()) {
                return null;
            }
            Map<String, String> headers = new HashMap<>();
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon > 0) {
                    headers.put(header.substring(0, colon).trim().toLowerCase(), header.substring(colon + 1).trim());
                }
            }
            return new Request(line, headers);
        }

        private String url() {
            return url("/file.bin");
        }

        private String url(String path) {
            return "http://" + socket.getInetAddress().getHostAddress() + ":" + socket.getLocalPort() + path;
        }

        private int requests() {
            return requests.get();
        }

        private String lastRange() {
            return lastRange;
        }

        private String lastIfRange() {
            return lastIfRange;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            socket.close();
        }
    }
}
