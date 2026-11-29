package bzh.stackbzh.org.notification;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Envoie des notifications vers un webhook Discord (embed colore) : erreurs metier de l'API
 * (rouge) et comptes rendus de mise a jour des donnees (vert / bleu / orange selon l'issue).
 *
 * <ul>
 *   <li>Desactive si {@code app.notifications.discord-webhook-url} est vide.</li>
 *   <li>Envoi ASYNCHRONE (thread daemon dedie) : ne ralentit jamais une requete ni une mise a jour. La file est
 *       BORNEE ({@value #MAX_QUEUE} messages) : une rafale d'erreurs ne peut pas faire grossir la memoire sans limite,
 *       les messages en trop sont abandonnes (log WARN).</li>
 *   <li>Ne leve JAMAIS d'exception : un echec d'envoi est seulement logge en WARN
 *       (sinon une panne Discord provoquerait des erreurs... qu'on essaierait de notifier).</li>
 *   <li>Anti-spam : un message de meme cle n'est pas renvoye pendant {@link #COOLDOWN_MS}. La cle vaut par defaut
 *       titre + details ; les erreurs dont le texte varie (500 : identifiants, valeurs) passent une cle explicite
 *       (type d'exception + lieu), sinon chaque occurrence du meme bug passait le filtre.</li>
 *   <li>Limite de debit Discord (HTTP 429) : attente du {@code retry_after} annonce (plafonnee), puis un nouvel
 *       essai.</li>
 * </ul>
 */
@Service
public class DiscordNotifier {

    private static final Logger log = LoggerFactory.getLogger(DiscordNotifier.class);

    /** Couleur de l'embed selon la nature du message. */
    public enum Level {
        INFO(0x388BFD),
        SUCCESS(0x2EA043),
        WARNING(0xD29922),
        ERROR(0xE74C3C);

        private final int color;

        Level(int color) {
            this.color = color;
        }

        public int color() {
            return color;
        }
    }

    /** Limite Discord : 4096 chars par description d'embed. On garde de la marge. */
    private static final int MAX_DESCRIPTION = 3500;
    static final long COOLDOWN_MS = 60_000;
    static final int MAX_QUEUE = 100;
    /** Au-dela, les cles expirees sont purgees (avant : tout etait efface, y compris les cles encore actives). */
    private static final int MAX_KEYS = 1000;
    /** Attente maximale demandee par un 429 que l'on accepte d'honorer. */
    private static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);

    private final String webhookUrl;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final AtomicBoolean queueFullLogged = new AtomicBoolean();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUE), r -> {
                Thread t = new Thread(r, "discord-notifier");
                t.setDaemon(true);
                return t;
            }, (task, pool) -> {
                if (queueFullLogged.compareAndSet(false, true)) {
                    log.warn("File des notifications Discord pleine ({} messages) : messages abandonnes.", MAX_QUEUE);
                }
            });
    private final Map<String, Long> lastSent = new ConcurrentHashMap<>();

    @Autowired
    public DiscordNotifier(NotificationProperties properties) {
        this(properties.discordWebhookUrl());
    }

    public DiscordNotifier(String webhookUrl) {
        this.webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        if (this.webhookUrl.isEmpty()) {
            log.warn("Notifications Discord DESACTIVEES (app.notifications.discord-webhook-url vide)");
        } else {
            log.info("Notifications Discord activees");
        }
    }

    public boolean isEnabled() {
        return !webhookUrl.isEmpty();
    }

    /**
     * Signale une erreur sur Discord (embed rouge). Non bloquant, jamais d'exception.
     *
     * @param title   titre court de l'embed (ex : "Routing indisponible (503)")
     * @param details description detaillee (tronquee a {@value #MAX_DESCRIPTION} chars)
     */
    public void notifyError(String title, String details) {
        notify(title, details, Level.ERROR);
    }

    /**
     * Comme {@link #notifyError(String, String)}, avec une cle anti-spam explicite : deux erreurs de meme cle a moins
     * d'une minute d'intervalle ne donnent qu'un message, meme si leurs details different.
     */
    public void notifyError(String title, String details, String dedupKey) {
        send(title, details, Level.ERROR, dedupKey);
    }

    /**
     * Envoie un message sur Discord avec la couleur du niveau donne. Non bloquant, jamais d'exception,
     * meme anti-spam que {@link #notifyError(String, String)}.
     */
    public void notify(String title, String details, Level level) {
        send(title, details, level, title + "|" + details);
    }

    private void send(String title, String details, Level level, String dedupKey) {
        if (webhookUrl.isEmpty()) {
            return;
        }
        if (!acquireSlot(dedupKey == null ? title : dedupKey, System.currentTimeMillis())) {
            return;
        }
        if (!executor.isShutdown()) {
            executor.execute(() -> deliver(title, details, level));
        }
    }

    /** Atomique : deux threads qui signalent la meme erreur au meme instant n'envoient qu'un message. */
    boolean acquireSlot(String key, long now) {
        if (lastSent.size() > MAX_KEYS) {
            lastSent.values().removeIf(sentAt -> now - sentAt >= COOLDOWN_MS);
        }
        boolean[] accepted = {false};
        lastSent.compute(key, (k, previous) -> {
            if (previous != null && now - previous < COOLDOWN_MS) {
                return previous;
            }
            accepted[0] = true;
            return now;
        });
        return accepted[0];
    }

    private void deliver(String title, String details, Level level) {
        try {
            String description = details == null ? "" : details;
            if (description.length() > MAX_DESCRIPTION) {
                description = description.substring(0, MAX_DESCRIPTION) + "\n[... tronque]";
            }
            Map<String, Object> embed = Map.of(
                    "title", title,
                    "description", description,
                    "color", level.color(),
                    "timestamp", Instant.now().toString());
            String body = mapper.writeValueAsString(Map.of("embeds", List.of(embed)));
            HttpRequest request = HttpRequest.newBuilder(URI.create(webhookUrl))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                Duration wait = retryAfter(response);
                log.info("Webhook Discord : limite de debit atteinte, nouvel essai dans {} ms.", wait.toMillis());
                Thread.sleep(wait.toMillis());
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            }
            if (response.statusCode() >= 300) {
                log.warn("Webhook Discord : HTTP {} - {}", response.statusCode(), response.body());
            } else {
                queueFullLogged.set(false);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Echec d'envoi de la notification Discord : {}", e.toString());
        }
    }

    /** Discord annonce l'attente en secondes decimales ({@code retry_after}) dans le corps, sinon {@code Retry-After}. */
    Duration retryAfter(HttpResponse<String> response) {
        double seconds = 1;
        try {
            JsonNode node = mapper.readTree(response.body());
            if (node != null && node.has("retry_after")) {
                seconds = node.get("retry_after").asDouble();
            } else {
                seconds = response.headers().firstValue("Retry-After").map(Double::parseDouble).orElse(1.0);
            }
        } catch (RuntimeException e) {
            log.debug("Reponse 429 sans delai lisible : {}", e.toString());
        }
        Duration wait = Duration.ofMillis((long) Math.max(0, seconds * 1000));
        return wait.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : wait;
    }

    /** Laisse partir les messages deja en file (compte rendu d'arret, derniere erreur) avant la fin de la JVM. */
    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("Notifications Discord encore en file a l'arret : abandonnees.");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }
}
