package bzh.stackbzh.org.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration {@code app.notifications.*}.
 *
 * @param discordWebhookUrl webhook Discord des alertes et comptes rendus ; vide = notifications desactivees.
 *                          C'est un SECRET (quiconque le connait peut poster dans le salon) : il vient de
 *                          {@code APP_DISCORD_WEBHOOK}, jamais du yml versionne.
 */
@ConfigurationProperties("app.notifications")
public record NotificationProperties(@DefaultValue("") String discordWebhookUrl) {

    @Override
    public String toString() {
        // Jamais le webhook dans un log ou un message d'erreur de liaison.
        return "NotificationProperties[discordWebhookUrl=" + (discordWebhookUrl.isBlank() ? "" : "***") + "]";
    }
}
