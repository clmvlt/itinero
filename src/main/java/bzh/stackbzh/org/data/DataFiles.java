package bzh.stackbzh.org.data;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * Version d'un fichier de donnees local. Convention : apres un telechargement reussi (et, pour une mise a jour, apres
 * une reconstruction reussie), le mtime du fichier est aligne sur le {@code Last-Modified} distant ; le fichier porte
 * donc sa date de publication, sans fichier de metadonnees a cote.
 */
public final class DataFiles {

    private static final Logger LOG = LoggerFactory.getLogger(DataFiles.class);

    private DataFiles() {
    }

    /**
     * Le fichier local est-il a jour par rapport a la version publiee ? Comparaison des dates de
     * publication (mtime local = Last-Modified du dernier telechargement) a la seconde pres ; si le
     * serveur n'annonce pas de date, on se rabat sur la taille annoncee. Fichier absent = pas a jour.
     */
    public static boolean isUpToDate(Path local, DataDownloadService.RemoteInfo remote) {
        if (!Files.isRegularFile(local)) {
            return false;
        }
        Instant localVersion = localVersion(local);
        if (remote.lastModified() != null && localVersion != null) {
            Instant remoteSeconds = remote.lastModified().truncatedTo(ChronoUnit.SECONDS);
            Instant localSeconds = localVersion.truncatedTo(ChronoUnit.SECONDS);
            return !remoteSeconds.isAfter(localSeconds);
        }
        return remote.contentLength() > 0 && remote.contentLength() == sizeQuietly(local);
    }

    /** Date de version du fichier local (= date de publication distante apres un telechargement), ou null. */
    public static Instant localVersion(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return Files.getLastModifiedTime(file).toInstant();
        } catch (IOException e) {
            return null;
        }
    }

    /** Taille du fichier, -1 s'il est absent ou illisible. */
    public static long sizeQuietly(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.size(file) : -1;
        } catch (IOException e) {
            return -1;
        }
    }

    public static Instant parseHttpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Donne au fichier la date de version {@code version} (sa date de publication, cf. javadoc de classe). Sans effet
     * si {@code version} est null (serveur sans {@code Last-Modified} : la comparaison se fait alors sur la taille).
     */
    public static void stampVersion(Path target, Instant remoteLastModified) {
        if (remoteLastModified == null) {
            return;
        }
        try {
            Files.setLastModifiedTime(target, FileTime.from(remoteLastModified));
        } catch (IOException e) {
            LOG.warn("Impossible d'aligner la date de {} sur la version publiee ({}).", target, remoteLastModified, e);
        }
    }
}
