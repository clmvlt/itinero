package bzh.stackbzh.org.common;

import java.time.ZoneId;

/** Fuseau de reference de l'API, defini une seule fois (constante utilisable dans une annotation). */
public final class Zones {

    /** Identifiant, pour les annotations ({@code @Scheduled(zone = ...)}, {@code @DefaultValue}). */
    public static final String PARIS_ID = "Europe/Paris";
    public static final ZoneId PARIS = ZoneId.of(PARIS_ID);

    private Zones() {
    }
}
