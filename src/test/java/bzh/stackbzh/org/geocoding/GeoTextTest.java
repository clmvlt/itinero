package bzh.stackbzh.org.geocoding;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeoTextTest {

    @Test
    void normalizationRemovesAccentsCaseAndLigatures() {
        assertEquals("sacre-coeur", GeoText.normalize("Sacré-Cœur"));
        assertEquals("laetitia", GeoText.normalize("Lætitia"));
    }

    @Test
    void lettersWithoutDecompositionAreFoldedInsteadOfSplittingTheWord() {
        assertEquals(List.of("strasse"), GeoText.rawTokens("Straße"));
        assertEquals(List.of("oresund"), GeoText.rawTokens("Øresund"));
        assertEquals(List.of("lodz"), GeoText.rawTokens("Łódź"));
        assertEquals(List.of("fief", "2"), GeoText.rawTokens("ﬁef ²"));
        assertEquals(List.of("ile", "de", "re"), GeoText.rawTokens("Île-de-Ré"));
    }

    @Test
    void tokensSplitOnAnyPunctuationIncludingTypographicApostrophe() {
        assertEquals(List.of("rue", "d", "alsace"), GeoText.rawTokens("Rue d'Alsace"));
        assertEquals(List.of("rue", "d", "alsace"), GeoText.rawTokens("Rue d’Alsace"));
        assertEquals(List.of("saint", "malo"), GeoText.rawTokens("Saint-Malo"));
        assertEquals(List.of(), GeoText.rawTokens("  "));
        assertEquals(List.of(), GeoText.rawTokens(null));
    }

    @Test
    void significantTokensDropStopWordsAndExpandAbbreviations() {
        assertEquals(List.of("rue", "bocage"), GeoText.significantTokens("Rue du Bocage"));
        assertEquals(List.of("saint", "malo"), GeoText.significantTokens("St Malo"));
        assertEquals(List.of("boulevard", "liberte"), GeoText.significantTokens("Bd de la Liberté"));
    }

    @Test
    void pluralsAreIgnoredButNotOnShortWordsOrNumbers() {
        assertEquals("pharmacie", GeoText.canonical("pharmacies"));
        assertEquals("bus", GeoText.canonical("bus"));
        assertEquals("cross", GeoText.canonical("cross"));
        assertEquals("12s", GeoText.canonical("12s"));
    }

    @Test
    void indexTextAcceptsEmptyParts() {
        assertEquals("rue paix 35000 renne", GeoText.indexText("Rue de la Paix", "", "35000", "Rennes"));
    }

    @Test
    void editDistanceIsBounded() {
        assertEquals(1, GeoText.editDistance("carefour", "carrefour", 2));
        assertEquals(0, GeoText.editDistance("rennes", "rennes", 1));
        assertEquals(2, GeoText.editDistance("abc", "xyz", 1));
        assertTrue(GeoText.editDistance("rennes", "paris", 2) > 2);
    }

    @Test
    void shortWordsAndNumbersAreNotCorrected() {
        assertEquals(0, GeoText.allowedEdits("rue"));
        assertEquals(0, GeoText.allowedEdits("35000"));
        assertEquals(1, GeoText.allowedEdits("paix"));
        assertEquals(2, GeoText.allowedEdits("carrefour"));
    }

    @Test
    void haversineKnownDistance() {
        double rennesNantes = GeoText.haversineMeters(48.1173, -1.6778, 47.2184, -1.5536);
        assertEquals(100_500, rennesNantes, 1000);
    }
}
