package bzh.stackbzh.org.status;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class StatusRegistry {

    public record ComponentInfo(String name, ComponentState state, String detail, long updatedAtMillis) {
    }

    public record DownloadInfo(String name, long downloadedBytes, long totalBytes, boolean done) {
    }

    /**
     * Derniere mise a jour des donnees (OSM + BAN) depuis le demarrage.
     * {@code state} : RUNNING, SUCCESS, UP_TO_DATE, PARTIAL ou FAILED ;
     * {@code finishedAtMillis} null tant que la mise a jour est en cours.
     */
    public record DataUpdateInfo(String trigger, DataUpdateState state, long startedAtMillis, Long finishedAtMillis,
                                 String summary) {
    }

    private final long startedAtMillis = System.currentTimeMillis();
    private final Map<String, ComponentInfo> components = new ConcurrentHashMap<>();
    /**
     * Ordre d'apparition, pour un affichage stable. {@code addIfAbsent} est atomique : l'ancien
     * {@code if (!contains) add} pouvait inscrire deux fois le meme nom (deux threads au meme instant).
     */
    private final CopyOnWriteArrayList<String> componentOrder = new CopyOnWriteArrayList<>();
    private final Map<String, DownloadInfo> downloads = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<String> downloadOrder = new CopyOnWriteArrayList<>();
    private volatile DataUpdateInfo lastDataUpdate;

    public void setComponent(String name, ComponentState state, String detail) {
        components.put(name, new ComponentInfo(name, state, detail, System.currentTimeMillis()));
        componentOrder.addIfAbsent(name);
    }

    public void updateDownload(String name, long downloadedBytes, long totalBytes, boolean done) {
        downloads.put(name, new DownloadInfo(name, downloadedBytes, totalBytes, done));
        downloadOrder.addIfAbsent(name);
    }

    public void setDataUpdate(DataUpdateInfo info) {
        this.lastDataUpdate = info;
    }

    public DataUpdateInfo lastDataUpdate() {
        return lastDataUpdate;
    }

    public List<ComponentInfo> components() {
        return componentOrder.stream().map(components::get).filter(Objects::nonNull).toList();
    }

    public List<DownloadInfo> downloads() {
        return downloadOrder.stream().map(downloads::get).filter(Objects::nonNull).toList();
    }

    public long startedAtMillis() {
        return startedAtMillis;
    }
}
