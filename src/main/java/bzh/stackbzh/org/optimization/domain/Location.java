package bzh.stackbzh.org.optimization.domain;

import java.util.Map;

/**
 * Point geographique du probleme (depot ou visite), avec ses temps de trajet vers les autres points.
 *
 * <p><b>Matrice indexee.</b> En production, toutes les locations partagent les MEMES tableaux
 * ({@link #setTravelMatrix}) et portent leur indice de ligne : {@link #getDrivingTimeTo} est une lecture de
 * tableau, appelee des millions de fois par le solveur. Avant, chaque location portait une
 * {@code Map<String, Long>} : un million d'entrees boxees pour 1000 points et un hachage de chaine dans la boucle
 * la plus chaude de Timefold. La {@code Map} reste acceptee ({@link #setDrivingTimeSeconds}) pour les tests qui
 * decrivent une petite matrice a la main.</p>
 */
public class Location {

    private final String id;
    private final double lat;
    private final double lon;

    /** Indice de ligne/colonne dans {@link #durations} ; -1 sans matrice indexee. */
    private int index = -1;
    private long[][] durations;
    private double[][] distances;

    private Map<String, Long> drivingTimeSeconds;

    public Location(String id, double lat, double lon) {
        this.id = id;
        this.lat = lat;
        this.lon = lon;
    }

    public String getId() {
        return id;
    }

    public double getLat() {
        return lat;
    }

    public double getLon() {
        return lon;
    }

    /**
     * Matrice partagee entre toutes les locations du probleme : {@code durations[index][j]} = temps (s) de cette
     * location vers celle d'indice {@code j}. {@code distances} (m) peut etre null.
     */
    public void setTravelMatrix(int index, long[][] durations, double[][] distances) {
        this.index = index;
        this.durations = durations;
        this.distances = distances;
    }

    /** Matrice decrite par identifiant (tests). */
    public void setDrivingTimeSeconds(Map<String, Long> drivingTimeSeconds) {
        this.drivingTimeSeconds = drivingTimeSeconds;
    }

    public int getIndex() {
        return index;
    }

    public long getDrivingTimeTo(Location other) {
        if (durations != null && other.durations == durations) {
            return durations[index][other.index];
        }
        if (drivingTimeSeconds == null) {
            throw new IllegalStateException("Matrice de temps non initialisee pour la location " + id);
        }
        Long time = drivingTimeSeconds.get(other.id);
        if (time == null) {
            throw new IllegalStateException("Temps de trajet manquant : " + id + " -> " + other.id);
        }
        return time;
    }

    /** Distance routiere (m) vers {@code other}, issue de la matrice ; NaN si elle n'est pas connue. */
    public double getDistanceMetersTo(Location other) {
        if (distances != null && other.distances == distances) {
            return distances[index][other.index];
        }
        return Double.NaN;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof Location other && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return id;
    }
}
