package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.common.Errors;
import bzh.stackbzh.org.geocoding.dto.AddressResult;
import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PreDestroy;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;

/**
 * Recherche d'adresses (BAN) et de points d'interet (OSM). Les deux index sont independants : ils se reconstruisent
 * separement, mais sont interroges d'un seul tenant. Les POI sont facultatifs : sans eux, la recherche d'adresse
 * fonctionne normalement.
 */
@Service
public class AddressSearchService {

    private static final Logger log = LoggerFactory.getLogger(AddressSearchService.class);
    public static final String COMPONENT = "Geocoding";
    public static final String POI_COMPONENT = "Points d'interet";

    /** Candidats par nature, classes finement ({@link GeoRanker}) : assez pour que proximite et pertinence s'expriment. */
    private static final int MIN_POOL = 200;
    private static final int POOL_PER_RESULT = 20;
    /**
     * Plafond des candidats lus par nature. Avant, {@code limit=50} en lisait 1000 par nature, soit 4000 documents
     * stockes par frappe, pour n'en garder que 50.
     */
    private static final int MAX_POOL = 300;

    /**
     * Lecteurs ouverts a un instant donne, et le cache des reponses calculees SUR CES lecteurs. Une bascule en publie
     * un nouveau, avec un cache vide : aucune reponse d'un ancien index ne peut survivre a une mise a jour.
     */
    private record View(MultiReader reader, IndexSearcher searcher, long addressCount, long poiCount, boolean hasPois,
                        Cache<SearchKey, List<AddressResult>> cache) {
    }

    /** Une recherche, a l'identique : la casse du texte n'y change rien (GeoText normalise), la position si. */
    private record SearchKey(String text, int limit, Double lat, Double lon, Set<GeoKind> kinds) {
    }

    private final Path banFile;
    private final Path osmFile;
    private final Path addressIndexPath;
    private final Path poiIndexPath;
    private final boolean rebuildOnStart;
    private final boolean poiEnabled;
    private final int poiWorkerThreads;
    private final double proximityScaleMeters;
    /** Nombre maximal de resultats gardes en cache (somme des tailles des reponses) ; 0 = pas de cache. */
    private final long cacheMaxResults;
    private final StatusRegistry status;

    /** Une seule construction ou bascule a la fois ; les recherches ne le prennent jamais. */
    private final ReentrantLock buildLock = new ReentrantLock();
    /**
     * Arret en cours : les constructions s'interrompent a leur prochain point d'avancement. Avant, l'arret attendait
     * la fin d'une indexation (5 a 7 min) sur {@code buildLock}, au-dela du delai d'arret accorde par Spring.
     */
    private volatile boolean closing;
    private Directory addressDirectory;
    private Directory poiDirectory;
    private volatile View view;

    @Autowired
    public AddressSearchService(
            @Value("${app.geocoding.ban-file}") String banFile,
            @Value("${app.geocoding.index-dir}") String indexDir,
            @Value("${app.geocoding.rebuild-on-start}") boolean rebuildOnStart,
            @Value("${app.geocoding.proximity-scale-meters}") double proximityScaleMeters,
            @Value("${app.routing.osm-file}") String osmFile,
            @Value("${app.geocoding.poi.enabled:true}") boolean poiEnabled,
            @Value("${app.geocoding.poi.index-dir:data/poi-index}") String poiIndexDir,
            @Value("${app.geocoding.poi.worker-threads:4}") int poiWorkerThreads,
            @Value("${app.geocoding.cache-max-results:100000}") long cacheMaxResults,
            StatusRegistry status) {
        this.banFile = Path.of(banFile);
        this.addressIndexPath = Path.of(indexDir);
        this.rebuildOnStart = rebuildOnStart;
        this.proximityScaleMeters = proximityScaleMeters > 0 ? proximityScaleMeters : 10000.0;
        this.osmFile = Path.of(osmFile);
        this.poiEnabled = poiEnabled;
        this.poiIndexPath = Path.of(poiIndexDir);
        this.poiWorkerThreads = Math.max(1, poiWorkerThreads);
        this.cacheMaxResults = Math.max(0, cacheMaxResults);
        this.status = status;
    }

    /** Constructeur de test : cache par defaut. */
    public AddressSearchService(String banFile, String indexDir, boolean rebuildOnStart, double proximityScaleMeters,
                                String osmFile, boolean poiEnabled, String poiIndexDir, int poiWorkerThreads,
                                StatusRegistry status) {
        this(banFile, indexDir, rebuildOnStart, proximityScaleMeters, osmFile, poiEnabled, poiIndexDir,
                poiWorkerThreads, 100_000, status);
    }

    // ------------------------------------------------------------------ cycle de vie

    /** Charge l'index des adresses, ou le construit s'il manque ou n'a plus le bon schema. */
    public void initialize() {
        buildLock.lock();
        try {
            try {
                boolean current = hasCurrentIndex(addressIndexPath);
                if (rebuildOnStart || !current) {
                    if (Files.exists(banFile)) {
                        buildAddressIndex();
                    } else if (!current) {
                        String msg = "CSV BAN absent (" + banFile + ") et aucun index utilisable. Voir data/README.md.";
                        log.warn("Geocoding DESACTIVE : {}", msg);
                        status.setComponent(COMPONENT, ComponentState.DISABLED, msg);
                        return;
                    } else {
                        log.info("CSV BAN absent mais index existant : on garde l'index en place.");
                    }
                } else {
                    status.setComponent(COMPONENT, ComponentState.INITIALIZING, "Chargement de l'index d'adresses...");
                }
                publishView();
                markAddressesReady();
            } catch (Exception e) {
                log.error("Echec de l'initialisation de la recherche d'adresse : geocoding desactive.", e);
                status.setComponent(COMPONENT, ComponentState.ERROR, "Echec : " + Errors.describe(e));
            }
        } finally {
            buildLock.unlock();
        }
    }

    /** Charge ou construit l'index des POI, apres celui des adresses dont il tire les communes. */
    public void initializePoi() {
        if (!poiEnabled) {
            status.setComponent(POI_COMPONENT, ComponentState.DISABLED, "Desactive (app.geocoding.poi.enabled=false).");
            return;
        }
        buildLock.lock();
        try {
            try {
                if (!rebuildOnStart && hasCurrentIndex(poiIndexPath)) {
                    publishView();
                    markPoiReady();
                    return;
                }
            } catch (Exception e) {
                log.warn("Index des POI illisible : reconstruction.", e);
            }
            buildPoi(); // un echec est deja trace dans le statut : le demarrage continue
        } finally {
            buildLock.unlock();
        }
    }

    /**
     * Apres une mise a jour du fichier BAN. En cas d'echec, l'index precedent reste en service.
     *
     * @throws IndexBuildException si l'index n'a pas pu etre reconstruit (le statut le dit deja) : l'appelant doit le
     *                             savoir meme quand le geocoding reste pret, sinon le compte rendu annoncait « mis a
     *                             jour » sur un index refuse.
     */
    public void reload() {
        buildLock.lock();
        try {
            if (!Files.exists(banFile)) {
                throw new IndexBuildException("CSV BAN introuvable (" + banFile + ")", null);
            }
            try {
                buildAddressIndex();
                publishView();
                markAddressesReady();
            } catch (Exception e) {
                log.error("Echec de la reconstruction de l'index d'adresses.", e);
                keepServing(COMPONENT, isReady(), e);
                throw new IndexBuildException("Index d'adresses non reconstruit", e);
            }
        } finally {
            buildLock.unlock();
        }
    }

    /**
     * Apres une mise a jour du fichier OSM. En cas d'echec, l'index precedent reste en service.
     *
     * @throws IndexBuildException si l'index n'a pas pu etre reconstruit (cf. {@link #reload()})
     */
    public void rebuildPoiIndex() {
        if (!poiEnabled) {
            return;
        }
        buildLock.lock();
        try {
            Exception error = buildPoi();
            if (error != null) {
                throw new IndexBuildException("Index des points d'interet non reconstruit", error);
            }
        } finally {
            buildLock.unlock();
        }
    }

    /** @return l'erreur de construction (deja tracee dans le statut), ou null si l'index est en service. */
    private Exception buildPoi() {
        if (!Files.exists(osmFile)) {
            String msg = "Fichier OSM absent (" + osmFile + ") : pas de points d'interet.";
            log.warn("POI DESACTIVES : {}", msg);
            status.setComponent(POI_COMPONENT, ComponentState.DISABLED, msg);
            return null;
        }
        try {
            log.info("Construction de l'index des points d'interet a partir de {}...", osmFile);
            status.setComponent(POI_COMPONENT, ComponentState.INITIALIZING,
                    "Extraction des points d'interet du fichier OSM...");
            Files.createDirectories(poiIndexPath);
            PoiIndexBuilder.build(osmFile, poiDirectory(), isReady() ? addressDirectory() : null, poiWorkerThreads,
                    poiCount(), unlessClosing(count -> status.setComponent(POI_COMPONENT, ComponentState.INITIALIZING,
                            "Indexation des points d'interet : " + count + "...")));
            publishView();
            markPoiReady();
            return null;
        } catch (Exception e) {
            log.error("Echec de la construction de l'index des points d'interet.", e);
            keepServing(POI_COMPONENT, poiCount() > 0, e);
            return e;
        }
    }

    /** Point d'avancement d'une construction : c'est la qu'elle s'interrompt si l'application s'arrete. */
    private LongConsumer unlessClosing(LongConsumer progress) {
        return count -> {
            if (closing) {
                throw new CancellationException("Arret de l'application : construction de l'index interrompue");
            }
            progress.accept(count);
        };
    }

    private void buildAddressIndex() throws IOException {
        log.info("Construction de l'index d'adresses a partir de {} (peut prendre plusieurs minutes)...", banFile);
        status.setComponent(COMPONENT, isReady() ? ComponentState.READY : ComponentState.INITIALIZING,
                "Construction de l'index d'adresses...");
        Files.createDirectories(addressIndexPath);
        View current = view;
        long previousCount = current != null ? current.addressCount() : 0;
        BanIndexBuilder.build(banFile, addressDirectory(), previousCount, unlessClosing(count -> status.setComponent(
                COMPONENT, isReady() ? ComponentState.READY : ComponentState.INITIALIZING,
                "Indexation des adresses : " + count + "...")));
    }

    private void keepServing(String component, boolean stillServing, Exception cause) {
        String described = Errors.describe(cause);
        if (stillServing) {
            status.setComponent(component, ComponentState.READY, "Pret - ancienne version conservee (echec : " + described + ").");
        } else {
            status.setComponent(component, ComponentState.ERROR, "Echec : " + described);
        }
    }

    private void markAddressesReady() {
        status.setComponent(COMPONENT, ComponentState.READY, "Index d'adresses pret (" + documentCount() + " adresses).");
    }

    private void markPoiReady() {
        status.setComponent(POI_COMPONENT, ComponentState.READY, "Index des points d'interet pret (" + poiCount() + " POI).");
    }

    private static boolean hasCurrentIndex(Path path) throws IOException {
        if (!Files.isDirectory(path)) {
            return false;
        }
        try (Directory dir = FSDirectory.open(path)) {
            return GeoEntry.hasCurrentSchema(dir);
        }
    }

    /** true si un index d'adresses utilisable existe deja : le fichier source n'a alors pas besoin d'etre telecharge. */
    public boolean hasUsableAddressIndex() {
        try {
            return hasCurrentIndex(addressIndexPath);
        } catch (IOException e) {
            return false;
        }
    }

    private Directory addressDirectory() throws IOException {
        if (addressDirectory == null) {
            addressDirectory = FSDirectory.open(addressIndexPath);
        }
        return addressDirectory;
    }

    private Directory poiDirectory() throws IOException {
        if (poiDirectory == null) {
            poiDirectory = FSDirectory.open(poiIndexPath);
        }
        return poiDirectory;
    }

    private void publishView() throws IOException {
        List<IndexReader> readers = new ArrayList<>();
        boolean hasAddresses = hasCurrentIndex(addressIndexPath);
        boolean hasPois = poiEnabled && hasCurrentIndex(poiIndexPath);
        MultiReader reader;
        IndexSearcher searcher;
        long addresses;
        long pois;
        try {
            if (hasAddresses) {
                readers.add(DirectoryReader.open(addressDirectory()));
            }
            if (hasPois) {
                readers.add(DirectoryReader.open(poiDirectory()));
            }
            if (readers.isEmpty()) {
                return;
            }
            if (closing) {
                IOUtils.close(readers);
                return;
            }
            reader = new MultiReader(readers.toArray(new IndexReader[0]), true);
            searcher = new IndexSearcher(reader);
            addresses = searcher.count(new TermQuery(new Term(GeoEntry.FIELD_KIND, GeoKind.HOUSENUMBER.apiName())));
            pois = searcher.count(new TermQuery(new Term(GeoEntry.FIELD_KIND, GeoKind.POI.apiName())));
        } catch (IOException | RuntimeException e) {
            // Sans cela, un lecteur deja ouvert (adresses) fuyait quand l'ouverture du second (POI) echouait.
            IOUtils.closeWhileHandlingException(readers);
            throw e;
        }
        View previous = view;
        view = new View(reader, searcher, addresses, pois, hasPois, newCache());
        log.info("Index de recherche en service : {} adresses, {} POI.", addresses, pois);
        if (previous != null) {
            previous.reader().decRef();
        }
    }

    /**
     * Cache des reponses, borne par le nombre total de resultats gardes (~300 octets chacun : 100 000 = ~30 Mo).
     * L'autocompletion repete les memes debuts de frappe ("r", "re", "ren"...) d'un utilisateur a l'autre, et ce sont
     * justement les requetes les plus couteuses (prefixes courts, milliers de candidats).
     */
    private Cache<SearchKey, List<AddressResult>> newCache() {
        if (cacheMaxResults == 0) {
            return null;
        }
        return Caffeine.newBuilder()
                .maximumWeight(cacheMaxResults)
                .weigher((SearchKey key, List<AddressResult> results) -> results.size() + 1)
                .build();
    }

    /** Prend une reference sur le lecteur courant : une bascule pendant la recherche ne doit pas le fermer. */
    private View acquireView() {
        while (true) {
            View current = view;
            if (current == null || current.reader().tryIncRef()) {
                return current;
            }
        }
    }

    public boolean isReady() {
        View current = view;
        return current != null && current.addressCount() > 0;
    }

    public boolean isPoiReady() {
        return poiCount() > 0;
    }

    /** Nombre d'adresses numerotees indexees, ou -1 si l'index n'est pas charge. */
    public int documentCount() {
        View current = view;
        return current != null && current.addressCount() > 0 ? (int) current.addressCount() : -1;
    }

    public long poiCount() {
        View current = view;
        return current != null ? current.poiCount() : 0;
    }

    // ------------------------------------------------------------------ recherche

    public List<AddressResult> search(String text, int limit, Double lat, Double lon, Set<GeoKind> kinds) {
        View current = acquireView();
        if (current == null || current.addressCount() == 0) {
            if (current != null) {
                release(current);
            }
            throw new GeocodingUnavailableException(
                    "Recherche d'adresse indisponible : CSV BAN manquant ou index non construit (voir data/README.md).");
        }
        try {
            Cache<SearchKey, List<AddressResult>> cache = current.cache();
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
            List<AddressResult> results = List.copyOf(compute(current, text, limit, lat, lon, kinds));
            if (cache != null) {
                cache.put(key, results);
            }
            return results;
        } catch (IOException e) {
            throw new IllegalStateException("Erreur lors de la recherche d'adresse", e);
        } finally {
            release(current);
        }
    }

    private List<AddressResult> compute(View current, String text, int limit, Double lat, Double lon,
                                        Set<GeoKind> kinds) throws IOException {
        GeoQuery query = GeoQuery.parse(text);
        if (query.isEmpty() || kinds.isEmpty()) {
            return List.of();
        }
        int pool = Math.min(MAX_POOL, Math.max(MIN_POOL, limit * POOL_PER_RESULT));
        Set<GeoKind> searched = query.searchableKinds(kinds);
        int luceneSearches = 0;
        try {
            for (GeoQuery.Tier tier : query.tiers(current.reader(), kinds)) {
                // Reecriture UNE fois par palier : l'enumeration des termes proches (FuzzyQuery) etait refaite pour
                // chaque nature de resultat, soit jusqu'a 4 fois par palier.
                Query rewritten = current.searcher().rewrite(tier.query());
                List<ScoreDoc> hits = collectByKind(current.searcher(), rewritten, searched, pool, lat, lon);
                luceneSearches += searched.size();
                if (!hits.isEmpty()) {
                    GeoRanker ranker = new GeoRanker(query, tier.everyWordMatched());
                    return rank(current.searcher(), hits, ranker, limit, lat, lon);
                }
            }
            return List.of();
        } finally {
            // Recherches Lucene par appel (paliers x natures) : l'indicateur du cout d'une frappe, cf. lot perf.
            Metrics.summary("itinero.geocoding.lucene.searches").record(luceneSearches);
        }
    }

    private static void release(View current) {
        try {
            current.reader().decRef();
        } catch (IOException e) {
            log.warn("Fermeture de l'ancien index impossible", e);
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

    /**
     * Ne prend plus {@code buildLock} sans limite : une indexation en cours est interrompue a son prochain point
     * d'avancement ({@link #unlessClosing}). {@code commitOnClose=false} garantit qu'aucun index partiel n'est publie.
     */
    @PreDestroy
    public void close() throws IOException {
        closing = true;
        View current = view;
        view = null;
        if (current != null) {
            current.reader().decRef();
        }
        boolean locked = false;
        try {
            locked = buildLock.tryLock(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            log.warn("Une construction d'index ne s'est pas interrompue en {} s : repertoires laisses ouverts.",
                    CLOSE_WAIT_SECONDS);
            return;
        }
        try {
            IOUtils.close(addressDirectory, poiDirectory);
        } finally {
            buildLock.unlock();
        }
    }

    private static final int CLOSE_WAIT_SECONDS = 20;

    public static class GeocodingUnavailableException extends RuntimeException {
        public GeocodingUnavailableException(String message) {
            super(message);
        }
    }

    /** Reconstruction d'un index en echec ; l'index precedent, s'il existe, reste en service. */
    public static class IndexBuildException extends RuntimeException {
        public IndexBuildException(String message, Throwable cause) {
            super(cause != null ? message + " : " + Errors.describe(cause) : message, cause);
        }
    }
}
