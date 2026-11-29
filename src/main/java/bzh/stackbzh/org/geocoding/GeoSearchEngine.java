package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.geocoding.dto.AddressResult;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Metrics;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Une recherche sur une vue d'index : requetes successives ({@link GeoQuery#tiers}), un echantillon par nature,
 * classement final en Java ({@link GeoRanker}), dedoublonnage, et cache des reponses porte par la vue. Sans etat
 * propre : le cycle de vie des index est dans {@link AddressSearchService}.
 */
final class GeoSearchEngine {

    /** Candidats par nature, classes finement ({@link GeoRanker}) : assez pour que proximite et pertinence s'expriment. */
    private static final int MIN_POOL = 200;
    private static final int POOL_PER_RESULT = 20;
    /**
     * Plafond des candidats lus par nature. Avant, {@code limit=50} en lisait 1000 par nature, soit 4000 documents
     * stockes par frappe, pour n'en garder que 50.
     */
    private static final int MAX_POOL = 300;
    /** Score d'un POI homonyme d'une voie de sa commune, relatif a cette voie : juste derriere elle. */
    private static final double HOMONYM_POI_FACTOR = 0.99;

    /** Une recherche, a l'identique : la casse du texte n'y change rien (GeoText normalise), la position si. */
    record SearchKey(String text, int limit, Double lat, Double lon, Set<GeoKind> kinds) {
    }

    private final double proximityScaleMeters;
    /** Nombre maximal de resultats gardes en cache (somme des tailles des reponses) ; 0 = pas de cache. */
    private final long cacheMaxResults;

    GeoSearchEngine(double proximityScaleMeters, long cacheMaxResults) {
        this.proximityScaleMeters = proximityScaleMeters > 0 ? proximityScaleMeters : 10000.0;
        this.cacheMaxResults = Math.max(0, cacheMaxResults);
    }

    /**
     * Cache des reponses d'une vue, borne par le nombre total de resultats gardes (~300 octets chacun : 100 000 =
     * ~30 Mo). L'autocompletion repete les memes debuts de frappe ("r", "re", "ren"...) d'un utilisateur a l'autre,
     * et ce sont justement les requetes les plus couteuses (prefixes courts, milliers de candidats).
     */
    Cache<SearchKey, List<AddressResult>> newCache() {
        if (cacheMaxResults == 0) {
            return null;
        }
        return Caffeine.newBuilder()
                .maximumWeight(cacheMaxResults)
                .weigher((SearchKey key, List<AddressResult> results) -> results.size() + 1)
                .build();
    }

    /** La vue doit etre tenue par l'appelant ({@link GeoIndexHolder#acquire()}). */
    List<AddressResult> search(GeoIndexHolder.View view, String text, int limit, Double lat, Double lon,
                               Set<GeoKind> kinds) throws IOException {
        Cache<SearchKey, List<AddressResult>> cache = view.cache();
        SearchKey key = new SearchKey(text.strip().toLowerCase(Locale.ROOT), limit, lat, lon,
                kinds.isEmpty() ? Set.of() : EnumSet.copyOf(kinds));
        if (cache != null) {
            List<AddressResult> cached = cache.getIfPresent(key);
            if (cached != null) {
                Metrics.counter("itinero.geocoding.cache", "result", "hit").increment();
                return cached;
            }
            Metrics.counter("itinero.geocoding.cache", "result", "miss").increment();
        }
        List<AddressResult> results = List.copyOf(compute(view, text, limit, lat, lon, kinds));
        if (cache != null) {
            cache.put(key, results);
        }
        return results;
    }

    private List<AddressResult> compute(GeoIndexHolder.View view, String text, int limit, Double lat, Double lon,
                                        Set<GeoKind> kinds) throws IOException {
        GeoQuery query = GeoQuery.parse(text);
        if (query.isEmpty() || kinds.isEmpty()) {
            return List.of();
        }
        int pool = Math.min(MAX_POOL, Math.max(MIN_POOL, limit * POOL_PER_RESULT));
        Set<GeoKind> searched = query.searchableKinds(kinds);
        int luceneSearches = 0;
        try {
            for (GeoQuery.Tier tier : query.tiers(view.reader(), kinds)) {
                // Reecriture UNE fois par palier : l'enumeration des termes proches (FuzzyQuery) etait refaite pour
                // chaque nature de resultat, soit jusqu'a 4 fois par palier.
                Query rewritten = view.searcher().rewrite(tier.query());
                List<ScoreDoc> hits = collectByKind(view.searcher(), rewritten, searched, pool, lat, lon);
                luceneSearches += searched.size();
                if (!hits.isEmpty()) {
                    GeoRanker ranker = new GeoRanker(query, tier.everyWordMatched());
                    return rank(view.searcher(), hits, ranker, limit, lat, lon);
                }
            }
            return List.of();
        } finally {
            // Recherches Lucene par appel (paliers x natures) : l'indicateur du cout d'une frappe.
            Metrics.summary("itinero.geocoding.lucene.searches").record(luceneSearches);
        }
    }

    /**
     * Un echantillon par nature de resultat : mis en concurrence dans un seul echantillon, les milliers de voies
     * contenant "rennes" (dont le score BM25 ne dit rien de leur importance) en chasseraient la commune de Rennes.
     */
    private List<ScoreDoc> collectByKind(IndexSearcher searcher, Query tier, Set<GeoKind> kinds, int pool,
                                         Double lat, Double lon) throws IOException {
        List<ScoreDoc> hits = new ArrayList<>();
        for (GeoKind kind : kinds) {
            Query query = GeoQuery.ofKind(tier, kind);
            if (lat != null && lon != null) {
                query = GeoQuery.withProximity(query, lat, lon, proximityScaleMeters);
            }
            hits.addAll(List.of(searcher.search(query, pool).scoreDocs));
        }
        return hits;
    }

    private List<AddressResult> rank(IndexSearcher searcher, List<ScoreDoc> hits, GeoRanker ranker, int limit,
                                     Double lat, Double lon) throws IOException {
        var storedFields = searcher.storedFields();
        boolean hasPosition = lat != null && lon != null;

        record Ranked(GeoEntry entry, double distance, double score) {
        }
        List<Ranked> ranked = new ArrayList<>(hits.size());
        for (ScoreDoc hit : hits) {
            GeoEntry entry = GeoEntry.fromDocument(storedFields.document(hit.doc));
            double distance = hasPosition ? GeoText.haversineMeters(lat, lon, entry.lat(), entry.lon()) : Double.NaN;
            double score = ranker.score(entry, distance, proximityScaleMeters);
            ranked.add(new Ranked(entry, distance, score));
        }
        // Un POI qui porte exactement le nom d'une voie de sa commune (arret de tram "Quai de la Fosse", restaurant
        // "Le Canebiere") passe juste derriere cette voie : la voie est la reponse stable, le POI reste propose.
        Map<String, Double> bestStreet = new HashMap<>();
        for (Ranked r : ranked) {
            if (r.entry().kind() == GeoKind.STREET) {
                bestStreet.merge(homonymKey(r.entry()), r.score(), Math::max);
            }
        }
        if (!bestStreet.isEmpty()) {
            ranked.replaceAll(r -> {
                Double street = r.entry().kind() == GeoKind.POI ? bestStreet.get(homonymKey(r.entry())) : null;
                return street != null && r.score() >= street
                        ? new Ranked(r.entry(), r.distance(), street * HOMONYM_POI_FACTOR) : r;
            });
        }
        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed()
                .thenComparing(r -> r.entry().label()));

        List<AddressResult> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Ranked r : ranked) {
            if (seen.add(deduplicationKey(r.entry()))) {
                results.add(toResult(r.entry(), r.distance(), r.score()));
                if (results.size() >= limit) {
                    break;
                }
            }
        }
        return results;
    }

    /** Nom (sans le « Voie » generique de la BAN) et commune : egaux pour une voie et un POI qui porte son nom. */
    private static String homonymKey(GeoEntry entry) {
        return String.join(" ", GeoRanker.nameTokens(entry, List.of())) + "|"
                + String.join(" ", GeoText.rawTokens(entry.city()));
    }

    /**
     * Un meme commerce est parfois saisi deux fois dans OSM (un noeud et son batiment) : ~100 m d'ecart suffisent a les
     * confondre, sans fusionner deux magasins d'une meme enseigne dans une meme ville.
     */
    private static String deduplicationKey(GeoEntry entry) {
        String label = String.join(" ", GeoText.rawTokens(entry.label()));
        if (entry.kind() != GeoKind.POI) {
            return entry.kind() + "|" + label;
        }
        return "poi|" + String.join(" ", GeoText.rawTokens(entry.name()))
                + String.format(Locale.ROOT, "|%.3f|%.3f", entry.lat(), entry.lon());
    }

    private static AddressResult toResult(GeoEntry e, double distance, double score) {
        Double distanceMeters = Double.isNaN(distance) ? null : Math.round(distance * 10.0) / 10.0;
        boolean poi = e.kind() == GeoKind.POI;
        return new AddressResult(e.label(), e.houseNumber(), e.street(), e.postcode(), e.city(), e.lat(), e.lon(),
                e.kind().apiName(), distanceMeters, (float) score,
                poi ? e.name() : null, poi ? e.category() : null, poi ? e.categoryLabel() : null,
                poi && !e.brand().isEmpty() ? e.brand() : null);
    }
}
