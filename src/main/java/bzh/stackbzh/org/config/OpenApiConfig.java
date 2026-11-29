package bzh.stackbzh.org.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    /**
     * La version vient du build Maven ({@code META-INF/build-info.properties}, goal {@code build-info}) : avant, elle
     * etait ecrite a la main (0.4.0) et divergeait du pom (0.1.0). {@code dev} quand l'application tourne sans build.
     */
    @Bean
    public OpenAPI springOrgOpenAPI(ObjectProvider<BuildProperties> buildProperties) {
        BuildProperties build = buildProperties.getIfAvailable();
        return new OpenAPI()
                .info(new Info()
                        .title("spring-org API")
                        .version(build != null ? build.getVersion() : "dev")
                        .description("""
                                API **100 % locale** (aucune dependance a une API externe a l'execution) reunissant trois briques.
                                **Contrat v1** : toutes les routes metier sont prefixees par `/v1` ; `/status`, `/actuator/*` \
                                et la documentation restent a la racine (changements depuis la v0 : `docs/migration-v1.md`).

                                1. **Routing** (`/v1/routing`) — calcul d'itineraire et de matrices de temps et de distances via GraphHopper embarque, \
                                a partir d'un extrait OpenStreetMap de la France.
                                2. **Optimisation** (`/v1/optimization`) — resolution de tournees via Timefold : \
                                `/optimize` = ordre de passage optimal de N points (TSP/VRP/VRPTW, minimise le temps total) ; \
                                `/dispatch` = **repartition automatique** de N points (une centaine ou plus) en K tournees \
                                **equilibrees en duree** (zones geographiques coherentes, chaque vehicule utilise), sans \
                                s'appuyer sur la capacite ; temps de resolution choisi par requete. \
                                Les deux acceptent en OPTION des **missions appairees** (`shipments` : chargement a un \
                                endroit -> enlevement a un autre), servies par le meme vehicule et dans cet ordre.
                                3. **Geocoding** (`/v1/geocoding`) — recherche / autocompletion d'adresses, de voies et de communes \
                                (Base Adresse Nationale, BAN) et de **points d'interet** (commerces, enseignes, services publics, \
                                gares... extraits du meme fichier OpenStreetMap que le routing), via des index Lucene locaux.

                                ### Donnees
                                Les fichiers (OSM ~5 Go, BAN ~900 Mo) sont **telecharges automatiquement** au demarrage s'ils manquent. \
                                Ils sont ensuite **mis a jour automatiquement** par un pipeline commun : **(1) a chaque demarrage**, une fois \
                                les moteurs charges avec les donnees existantes (l'API reste servie pendant ce temps), si la source publie une \
                                version plus recente (requete HEAD, comparaison `Last-Modified` avec la version locale) ; **(2) tous les \
                                dimanches a 8h** (heure de Paris). Une mise a jour re-telecharge le fichier, reconstruit le graphe / les index \
                                et bascule a chaud. Pendant la reconstruction du graphe routier, `/v1/routing` et `/v1/optimization` renvoient \
                                **503** ; le geocoding reste disponible pendant la reconstruction de ses index. Chaque execution produit un \
                                **compte rendu** (declencheur, machine, versions publiees avant/apres, tailles, noeuds/aretes du graphe, \
                                adresses indexees, durees) publie sur le webhook Discord configure et resume dans `GET /status` \
                                (objet `dataUpdate`). Pendant qu'une brique n'a pas ses donnees, ses endpoints renvoient **503** \
                                (corps `application/problem+json`) ; consulter `GET /status` de chaque brique.

                                ### Codes de reponse transverses
                                - `200` succes
                                - `400` requete invalide (validation des champs, parametre non numerique, coordonnees hors bornes)
                                - `422` requete correcte mais sans solution (point en mer, aucune route entre deux points) : inutile de reessayer
                                - `429` trop de traitements lourds simultanes (resolutions `/v1/optimization/*`, matrices \
                                `/v1/routing/matrix`) : reessayer apres le delai de l'en-tete `Retry-After` (secondes)
                                - `500` erreur interne imprevue (detail dans les logs du serveur uniquement)
                                - `503` sous-systeme indisponible (donnees absentes / en cours de (re)construction)

                                ### Exploitation
                                - `GET /status` : etat detaille pour le tableau de bord `/` (toujours 200).
                                - `GET /actuator/health` : **200 si routing et geocoding sont prets, 503 sinon** (detail par \
                                moteur : `routing`, `geocoding`, `poi`) ; `/actuator/health/liveness` et `/actuator/health/readiness` \
                                pour un superviseur ou un load balancer.
                                - `GET /actuator/prometheus` : metriques (requetes HTTP par endpoint, duree des resolutions, \
                                taille des matrices, recherches Lucene par appel, JVM).
                                """)
                        .contact(new Contact().name("StackBZH"))
                        .license(new License().name("Proprietaire")));
    }
}
