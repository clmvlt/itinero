package bzh.stackbzh.org.notification;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Webhook simule en local : anti-spam, limite de debit Discord (429), desactivation. */
class DiscordNotifierTest {

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger rateLimitedResponses = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/webhook", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (rateLimitedResponses.getAndDecrement() > 0) {
                byte[] answer = "{\"message\":\"You are being rate limited.\",\"retry_after\":0.2,\"global\":false}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, answer.length);
                exchange.getResponseBody().write(answer);
            } else {
                bodies.add(body);
                exchange.sendResponseHeaders(204, -1);
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private DiscordNotifier notifier() {
        return new DiscordNotifier("http://127.0.0.1:" + server.getAddress().getPort() + "/webhook");
    }

    @Test
    void sameKeyWithinTheCooldownIsSentOnce() {
        DiscordNotifier notifier = notifier();
        // Deux 500 du meme bug : details differents (identifiants), meme cle -> un seul message.
        notifier.notifyError("Erreur interne (500)", "id=1", "500|NPE|Foo.bar:12");
        notifier.notifyError("Erreur interne (500)", "id=2", "500|NPE|Foo.bar:12");
        notifier.notifyError("Erreur interne (500)", "id=3", "500|NPE|Baz.qux:40");
        notifier.shutdown(); // attend la fin des envois en file
        assertEquals(2, bodies.size(), bodies.toString());
        assertTrue(bodies.get(0).contains("id=1"));
    }

    @Test
    void identicalMessagesAreSentOnceDifferentOnesAreAllSent() {
        DiscordNotifier notifier = notifier();
        notifier.notify("Mise a jour", "OSM a jour", DiscordNotifier.Level.INFO);
        notifier.notify("Mise a jour", "OSM a jour", DiscordNotifier.Level.INFO);
        notifier.notify("Mise a jour", "BAN a jour", DiscordNotifier.Level.SUCCESS);
        notifier.shutdown();
        assertEquals(2, bodies.size());
    }

    @Test
    void rateLimitedMessageIsRetriedAfterTheAnnouncedDelay() {
        // Avant : le 429 etait logge et le message perdu (compte rendu de mise a jour compris).
        rateLimitedResponses.set(1);
        DiscordNotifier notifier = notifier();
        notifier.notify("Compte rendu", "details", DiscordNotifier.Level.SUCCESS);
        notifier.shutdown();
        assertEquals(1, bodies.size(), "le message doit arriver au 2e essai");
    }

    @Test
    void cooldownIsPerKeyAndExpires() {
        DiscordNotifier notifier = new DiscordNotifier("");
        assertTrue(notifier.acquireSlot("k", 0));
        assertFalse(notifier.acquireSlot("k", DiscordNotifier.COOLDOWN_MS - 1));
        assertTrue(notifier.acquireSlot("autre", 10));
        assertTrue(notifier.acquireSlot("k", DiscordNotifier.COOLDOWN_MS));
    }

    @Test
    void emptyUrlDisablesEverything() {
        DiscordNotifier notifier = new DiscordNotifier("  ");
        assertFalse(notifier.isEnabled());
        notifier.notifyError("x", "y");
        notifier.shutdown();
        assertTrue(bodies.isEmpty());
    }
}
