package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.common.Errors;
import bzh.stackbzh.org.geocoding.dto.AddressResult;
import bzh.stackbzh.org.routing.RoutingProperties;
import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import jakarta.annotation.PreDestroy;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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

    private final Path banFile;
    private final Path osmFile;
    private final Path addressIndexPath;
    private final Path poiIndexPath;
    private final boolean rebuildOnStart;
    private final boolean poiEnabled;
    private final int poiWorkerThreads;
    /** Recherche sur la vue en service (requetes, classement, cache). */
    private final GeoSearchEngine engine;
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
    private final GeoIndexHolder holder = new GeoIndexHolder();

    @Autowired
    public AddressSearchService(GeocodingProperties properties, RoutingProperties routing, StatusRegistry status) {
        this(properties.banFile(), properties.indexDir(), properties.rebuildOnStart(),
                properties.proximityScaleMeters(), routing.osmFile(), properties.poi().enabled(),
                properties.poi().indexDir(), properties.poi().workerThreads(), properties.cacheMaxResults(), status);
    }

    public AddressSearchService(String banFile, String indexDir, boolean rebuildOnStart, double proximityScaleMeters,
                                String osmFile, boolean poiEnabled, String poiIndexDir, int poiWorkerThreads,
                                long cacheMaxResults, StatusRegistry status) {
        this.banFile = Path.of(banFile);
        this.addressIndexPath = Path.of(indexDir);
        this.rebuildOnStart = rebuildOnStart;
        this.osmFile = Path.of(osmFile);
        this.poiEnabled = poiEnabled;
        this.poiIndexPath = Path.of(poiIndexDir);
        this.poiWorkerThreads = Math.max(1, poiWorkerThreads);
        this.engine = new GeoSearchEngine(proximityScaleMeters, cacheMaxResults);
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
        GeoIndexHolder.View current = holder.current();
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
        holder.publish(new GeoIndexHolder.View(reader, searcher, addresses, pois, hasPois, engine.newCache()));
        log.info("Index de recherche en service : {} adresses, {} POI.", addresses, pois);
    }

    public boolean isReady() {
        GeoIndexHolder.View current = holder.current();
        return current != null && current.addressCount() > 0;
    }

    public boolean isPoiReady() {
        return poiCount() > 0;
    }

    /** Nombre d'adresses numerotees indexees, ou -1 si l'index n'est pas charge. */
    public int documentCount() {
        GeoIndexHolder.View current = holder.current();
        return current != null && current.addressCount() > 0 ? (int) current.addressCount() : -1;
    }

    public long poiCount() {
        GeoIndexHolder.View current = holder.current();
        return current != null ? current.poiCount() : 0;
    }

    // ------------------------------------------------------------------ recherche

    public List<AddressResult> search(String text, int limit, Double lat, Double lon, Set<GeoKind> kinds) {
        GeoIndexHolder.View current = holder.acquire();
        if (current == null || current.addressCount() == 0) {
            if (current != null) {
                GeoIndexHolder.release(current);
            }
            throw new GeocodingUnavailableException(
                    "Recherche d'adresse indisponible : CSV BAN manquant ou index non construit (voir data/README.md).");
        }
        try {
            return engine.search(current, text, limit, lat, lon, kinds);
        } catch (IOException e) {
            throw new IllegalStateException("Erreur lors de la recherche d'adresse", e);
        } finally {
            GeoIndexHolder.release(current);
        }
    }

    /**
     * Ne prend plus {@code buildLock} sans limite : une indexation en cours est interrompue a son prochain point
     * d'avancement ({@link #unlessClosing}). {@code commitOnClose=false} garantit qu'aucun index partiel n'est publie.
     */
    @PreDestroy
    public void close() throws IOException {
        closing = true;
        holder.retire();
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
