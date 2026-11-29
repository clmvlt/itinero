package bzh.stackbzh.org.data;

import bzh.stackbzh.org.common.DataPaths;
import bzh.stackbzh.org.data.DataDownloadService.DownloadResult;
import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.geocoding.GeocodingProperties;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.routing.RoutingProperties;
import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Telechargement INITIAL des fichiers de donnees au demarrage, uniquement si ni le fichier source
 * ni son cache derive n'existent. Les mises a jour ulterieures (nouvelle version publiee) sont du
 * ressort de {@link DataUpdateService}, qui recoit le resultat de ces telechargements initiaux
 * pour les mentionner dans son compte rendu.
 */
@Component
public class DataBootstrap {

    private static final Logger log = LoggerFactory.getLogger(DataBootstrap.class);

    private final boolean autoDownload;
    private final String osmFile;
    private final String osmUrl;
    private final String graphCache;
    private final String banFile;
    private final String banUrl;
    private final AddressSearchService addressSearchService;
    private final DataDownloadService downloadService;
    private final StatusRegistry status;

    public DataBootstrap(
            DataProperties data,
            RoutingProperties routing,
            GeocodingProperties geocoding,
            AddressSearchService addressSearchService,
            DataDownloadService downloadService,
            StatusRegistry status) {
        this.autoDownload = data.autoDownload();
        this.osmFile = routing.osmFile();
        this.osmUrl = routing.osmUrl();
        this.graphCache = routing.graphCache();
        this.banFile = geocoding.banFile();
        this.banUrl = geocoding.banUrl();
        this.addressSearchService = addressSearchService;
        this.downloadService = downloadService;
        this.status = status;
    }

    /** @return le resultat du telechargement initial, ou null si rien n'a ete telecharge (present, desactive ou echec). */
    public DownloadResult ensureOsm() {
        if (!autoDownload) {
            return null;
        }
        if (!Files.exists(Path.of(osmFile)) && !DataPaths.isNonEmptyDirectory(Path.of(graphCache))) {
            log.info("Fichier OSM manquant : telechargement (~5 Go, cela peut etre long)...");
            status.setComponent(RoutingEngine.COMPONENT, ComponentState.DOWNLOADING,
                    "Telechargement du reseau routier (~5 Go)...");
            return safeDownload(osmUrl, Path.of(osmFile));
        }
        return null;
    }

    /** @return le resultat du telechargement initial, ou null si rien n'a ete telecharge (present, desactive ou echec). */
    public DownloadResult ensureBan() {
        if (!autoDownload) {
            return null;
        }
        if (!Files.exists(Path.of(banFile)) && !addressSearchService.hasUsableAddressIndex()) {
            log.info("Fichier BAN manquant : telechargement (~900 Mo)...");
            status.setComponent(AddressSearchService.COMPONENT, ComponentState.DOWNLOADING,
                    "Telechargement des adresses BAN (~900 Mo)...");
            return safeDownload(banUrl, Path.of(banFile));
        }
        return null;
    }

    private DownloadResult safeDownload(String url, Path target) {
        try {
            return downloadService.download(url, target);
        } catch (Exception e) {
            log.error("Telechargement automatique echoue pour {}.", url, e);
            return null;
        }
    }
}
