package bzh.stackbzh.org.geocoding;

import com.graphhopper.reader.ReaderElement;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tags OpenStreetMap retenus comme points d'interet, avec leur libelle francais et les mots par lesquels on les
 * cherche ("essence" trouve une station-service qui ne s'appelle pas ainsi). Liste blanche : la France compte des
 * millions d'objets sans interet pour une recherche (bancs, poubelles, arrets de bus...).
 */
final class PoiCatalog {

    /**
     * Categorie d'un POI : {@code key} au format OSM ({@code shop=supermarket}). {@code importance} departage des
     * resultats de meme nom : chercher "ikea" vise le magasin plutot que la borne de recharge de son parking.
     */
    record Category(String key, String label, String searchTerms, float importance) {
    }

    private static final float MAJOR = 1.25f;
    private static final float NORMAL = 1f;
    private static final float MINOR = 0.7f;
    /** Un objet lie a Wikidata est notable : "Tour Eiffel" designe le monument, pas le tabac du meme nom. */
    private static final float NOTABLE_FACTOR = 1.4f;

    private static final Set<String> MAJOR_CATEGORIES = Set.of(
            "shop=supermarket", "shop=mall", "shop=department_store", "amenity=hospital", "amenity=townhall",
            "amenity=university", "railway=station", "aeroway=aerodrome", "tourism=museum", "tourism=attraction",
            "tourism=theme_park", "tourism=zoo", "leisure=stadium", "historic=castle", "historic=monument");
    private static final Set<String> MINOR_CATEGORIES = Set.of(
            "amenity=charging_station", "amenity=parking", "amenity=car_wash", "amenity=car_rental");

    /** Ordre de priorite quand un objet porte plusieurs tags (un supermarche avec {@code building=retail}...). */
    private static final List<String> KEYS = List.of(
            "shop", "amenity", "healthcare", "tourism", "leisure", "office", "craft", "railway", "aeroway",
            "historic", "natural", "place");

    /** Pour ces cles, toute valeur est retenue ; celles absentes de la table prennent ce libelle generique. */
    private static final Map<String, Category> OPEN_KEYS = Map.of(
            "shop", new Category("shop", "Commerce", "magasin boutique", NORMAL),
            "office", new Category("office", "Bureau", "entreprise societe", MINOR),
            "craft", new Category("craft", "Artisan", "artisanat", NORMAL),
            "healthcare", new Category("healthcare", "Sante", "soin medical", NORMAL));

    private static final Map<String, Category> TABLE = new HashMap<>();

    static {
        // Commerces
        add("shop", "supermarket", "Supermarche", "magasin courses alimentation");
        add("shop", "convenience", "Superette", "epicerie alimentation magasin courses");
        add("shop", "bakery", "Boulangerie", "pain patisserie");
        add("shop", "pastry", "Patisserie", "gateau boulangerie");
        add("shop", "butcher", "Boucherie", "viande charcuterie");
        add("shop", "greengrocer", "Primeur", "fruit legume");
        add("shop", "seafood", "Poissonnerie", "poisson");
        add("shop", "cheese", "Fromagerie", "fromage");
        add("shop", "alcohol", "Caviste", "vin alcool");
        add("shop", "wine", "Caviste", "vin");
        add("shop", "chocolate", "Chocolatier", "chocolat");
        add("shop", "department_store", "Grand magasin", "magasin");
        add("shop", "mall", "Centre commercial", "magasin galerie");
        add("shop", "clothes", "Vetements", "habillement boutique");
        add("shop", "shoes", "Chaussures", "boutique");
        add("shop", "hairdresser", "Coiffeur", "coiffure salon");
        add("shop", "beauty", "Institut de beaute", "esthetique");
        add("shop", "florist", "Fleuriste", "fleur");
        add("shop", "books", "Librairie", "livre");
        add("shop", "newsagent", "Presse", "journal tabac");
        add("shop", "tobacco", "Tabac", "buraliste");
        add("shop", "optician", "Opticien", "lunette");
        add("shop", "doityourself", "Bricolage", "magasin outillage");
        add("shop", "hardware", "Quincaillerie", "bricolage");
        add("shop", "garden_centre", "Jardinerie", "jardin plante");
        add("shop", "furniture", "Ameublement", "meuble magasin");
        add("shop", "electronics", "Electronique", "magasin");
        add("shop", "computer", "Informatique", "ordinateur magasin");
        add("shop", "mobile_phone", "Telephonie", "telephone portable");
        add("shop", "sports", "Articles de sport", "magasin");
        add("shop", "car", "Concessionnaire", "automobile voiture");
        add("shop", "car_repair", "Garage", "automobile reparation mecanicien");
        add("shop", "bicycle", "Velociste", "velo cycle");
        add("shop", "laundry", "Laverie", "pressing");
        add("shop", "dry_cleaning", "Pressing", "laverie");
        // Sante
        add("amenity", "pharmacy", "Pharmacie", "medicament sante");
        add("amenity", "hospital", "Hopital", "urgence sante chu centre hospitalier");
        add("amenity", "clinic", "Clinique", "sante");
        add("amenity", "doctors", "Medecin", "docteur cabinet medical sante");
        add("amenity", "dentist", "Dentiste", "sante");
        add("amenity", "veterinary", "Veterinaire", "animaux");
        add("amenity", "nursing_home", "Maison de retraite", "ehpad");
        add("amenity", "social_facility", "Etablissement social", "ehpad maison retraite");
        // Restauration, sorties
        add("amenity", "restaurant", "Restaurant", "manger");
        add("amenity", "fast_food", "Restauration rapide", "fast food restaurant manger");
        add("amenity", "cafe", "Cafe", "salon the");
        add("amenity", "bar", "Bar", "boire");
        add("amenity", "pub", "Pub", "bar");
        add("amenity", "ice_cream", "Glacier", "glace");
        add("amenity", "nightclub", "Discotheque", "boite nuit");
        add("amenity", "cinema", "Cinema", "film salle");
        add("amenity", "theatre", "Theatre", "spectacle salle");
        add("amenity", "arts_centre", "Centre culturel", "art culture");
        add("amenity", "casino", "Casino", "jeu");
        add("amenity", "community_centre", "Salle communale", "salle polyvalente maison quartier");
        add("amenity", "conference_centre", "Centre de congres", "congres");
        add("amenity", "events_venue", "Salle d'evenements", "salle reception");
        // Services publics, education
        add("amenity", "townhall", "Mairie", "hotel ville");
        add("amenity", "post_office", "Bureau de poste", "poste courrier");
        add("amenity", "police", "Police", "gendarmerie commissariat");
        add("amenity", "fire_station", "Caserne de pompiers", "pompier sdis");
        add("amenity", "courthouse", "Tribunal", "justice palais");
        add("amenity", "library", "Bibliotheque", "mediatheque livre");
        add("amenity", "school", "Ecole", "college lycee etablissement scolaire");
        add("amenity", "kindergarten", "Creche", "maternelle garderie");
        add("amenity", "college", "Lycee", "etablissement");
        add("amenity", "university", "Universite", "faculte campus");
        add("amenity", "place_of_worship", "Lieu de culte", "eglise cathedrale mosquee temple synagogue chapelle");
        add("amenity", "marketplace", "Marche", "halle");
        add("amenity", "bank", "Banque", "agence");
        // Transports
        add("amenity", "fuel", "Station-service", "essence carburant gazole pompe");
        add("amenity", "charging_station", "Borne de recharge", "electrique voiture");
        add("amenity", "parking", "Parking", "stationnement garer");
        add("amenity", "car_rental", "Location de voitures", "loueur");
        add("amenity", "car_wash", "Station de lavage", "lavage voiture");
        add("amenity", "bus_station", "Gare routiere", "bus car autocar");
        add("amenity", "ferry_terminal", "Gare maritime", "ferry bateau embarcadere");
        add("railway", "station", "Gare", "sncf train ferroviaire");
        add("railway", "halt", "Halte ferroviaire", "gare sncf train");
        add("aeroway", "aerodrome", "Aeroport", "aerodrome avion");
        add("aeroway", "terminal", "Terminal d'aeroport", "aeroport avion");
        // Tourisme, loisirs
        add("tourism", "hotel", "Hotel", "hebergement dormir");
        add("tourism", "motel", "Motel", "hotel hebergement");
        add("tourism", "hostel", "Auberge de jeunesse", "hebergement");
        add("tourism", "guest_house", "Chambre d'hotes", "hebergement gite");
        add("tourism", "camp_site", "Camping", "hebergement");
        add("tourism", "caravan_site", "Aire de camping-car", "camping");
        add("tourism", "museum", "Musee", "exposition culture");
        add("tourism", "gallery", "Galerie d'art", "exposition");
        add("tourism", "attraction", "Site touristique", "attraction tourisme monument visite");
        add("tourism", "viewpoint", "Point de vue", "panorama");
        add("tourism", "zoo", "Zoo", "parc animalier");
        add("tourism", "aquarium", "Aquarium", "poisson");
        add("tourism", "theme_park", "Parc d'attractions", "loisir");
        add("leisure", "park", "Parc", "jardin square");
        add("leisure", "garden", "Jardin", "parc");
        add("leisure", "sports_centre", "Centre sportif", "salle sport gymnase");
        add("leisure", "stadium", "Stade", "sport");
        add("leisure", "swimming_pool", "Piscine", "natation");
        add("leisure", "fitness_centre", "Salle de sport", "fitness musculation");
        add("leisure", "golf_course", "Golf", "sport");
        add("leisure", "marina", "Port de plaisance", "bateau");
        add("leisure", "water_park", "Parc aquatique", "piscine");
        add("leisure", "nature_reserve", "Reserve naturelle", "nature");
        add("historic", "castle", "Chateau", "monument forteresse");
        add("historic", "monument", "Monument", "historique");
        add("historic", "memorial", "Memorial", "monument");
        add("historic", "ruins", "Ruines", "monument");
        add("historic", "archaeological_site", "Site archeologique", "fouille");
        add("natural", "beach", "Plage", "mer");
        add("natural", "peak", "Sommet", "montagne pic");
        // Lieux habites que la BAN ne nomme pas toujours
        add("place", "suburb", "Quartier", "");
        add("place", "quarter", "Quartier", "");
        add("place", "neighbourhood", "Quartier", "");
        add("place", "hamlet", "Hameau", "lieu dit");
        add("place", "locality", "Lieu-dit", "");
        add("place", "island", "Ile", "");
    }

    private PoiCatalog() {
    }

    private static void add(String key, String value, String label, String terms) {
        String fullKey = key + "=" + value;
        float importance = MAJOR_CATEGORIES.contains(fullKey) ? MAJOR : MINOR_CATEGORIES.contains(fullKey) ? MINOR : NORMAL;
        TABLE.put(fullKey, new Category(fullKey, label, terms, importance));
    }

    /** Importance de cet objet : celle de sa categorie, relevee s'il est notable. */
    static float importance(ReaderElement element, Category category) {
        return category.importance() * (element.getTag("wikidata") != null ? NOTABLE_FACTOR : 1f);
    }

    /** Categorie de l'objet, ou null s'il n'interesse pas la recherche. */
    static Category classify(ReaderElement element) {
        for (String key : KEYS) {
            String value = element.getTag(key);
            if (value == null || value.equals("no") || value.equals("vacant")) {
                continue;
            }
            Category known = TABLE.get(key + "=" + value);
            if (known != null) {
                return known;
            }
            Category generic = OPEN_KEYS.get(key);
            if (generic != null) {
                return new Category(key + "=" + value, generic.label(), generic.searchTerms(), generic.importance());
            }
        }
        return null;
    }
}
