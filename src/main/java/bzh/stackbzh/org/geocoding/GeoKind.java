package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.common.InvalidRequestException;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Nature d'un resultat de recherche ; {@link #apiName()} est la valeur exposee dans le champ {@code type}. */
public enum GeoKind {
    HOUSENUMBER("housenumber"),
    STREET("street"),
    MUNICIPALITY("municipality"),
    POI("poi");

    private final String apiName;

    GeoKind(String apiName) {
        this.apiName = apiName;
    }

    public String apiName() {
        return apiName;
    }

    static GeoKind fromApiName(String name) {
        return Arrays.stream(values())
                .filter(k -> k.apiName.equalsIgnoreCase(name.trim()))
                .findFirst()
                .orElseThrow(() -> new InvalidRequestException("Type de resultat inconnu : '" + name.trim()
                        + "'. Valeurs possibles : housenumber, street, municipality, poi."));
    }

    /** Liste de la requete vers un ensemble ; absente ou vide = tous les types. */
    public static Set<GeoKind> parseAll(List<String> names) {
        if (names == null || names.isEmpty()) {
            return EnumSet.allOf(GeoKind.class);
        }
        return names.stream()
                .filter(n -> !n.isBlank())
                .map(GeoKind::fromApiName)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(GeoKind.class)));
    }
}
